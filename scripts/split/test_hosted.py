"""The public host: what verify_stack.py --hosted refuses, the settings check, the watch and the attachments in a backup."""
import copy
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest import mock

import hosted_env
import hosted_watch
import recovery

ROOT = Path(__file__).resolve().parents[2]
VERIFY = Path(__file__).with_name('verify_stack.py')
OVERLAYS = ('compose.split.yml', 'compose.split.web.yml', 'compose.split.smtp.yml', 'compose.split.hosted.yml')
METRICS = ('compose.split.metrics.yml', 'compose.split.hosted-metrics.yml')
SITE_KEY = '0x4AAAAAAAreviewedkey000'


def openssl(*args):
    subprocess.run(['openssl', *args], check=True, capture_output=True)


def certificate(folder, *names, issuer=None):
    """Write tls_fullchain and tls_privkey, self-signed or from the test authority `issuer`."""
    config = [('-addext', 'subjectAltName=' + ','.join('DNS:' + name for name in names)),
              ('-addext', 'extendedKeyUsage=serverAuth')]
    signed = ('-CA', str(issuer / 'ca.pem'), '-CAkey', str(issuer / 'ca.key')) if issuer else ()
    openssl('req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-noenc', '-days', '9',
            '-subj', '/CN=' + names[0], *(part for pair in config for part in pair), *signed,
            '-addext', 'basicConstraints=critical,CA:FALSE',
            '-keyout', str(folder / 'tls_privkey'), '-out', str(folder / 'tls_fullchain'))


class Hosted(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.folder = Path(temp.name)
        openssl('req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-noenc', '-days', '9',
                '-subj', '/CN=Rehearsal', '-keyout', str(cls.folder / 'ca.key'), '-out', str(cls.folder / 'ca.pem'))
        cls.secrets = cls.folder / 'secrets'
        cls.secrets.mkdir()

    def setUp(self):
        certificate(self.secrets, 'app.devflow.test', 'files.devflow.test', issuer=self.folder)
        (self.secrets / 'auth_turnstile').write_text('0x4AAAAAAAreviewedsecret0000000000\n')

    def render(self, *overlays, host='app.devflow.test', files='files.devflow.test', port='', bind='127.0.0.1', **env):
        env = {**{key: os.environ[key] for key in ('PATH', 'HOME') if key in os.environ},
               'COMPOSE_ENV_FILES': '/dev/null', 'SPLIT_SECRETS': str(self.secrets), 'COMPOSE_PROJECT_NAME': 'hosted-policy',
               'DEVFLOW_RELEASE': '0123456789ab', 'DEVFLOW_EDGE_HOST': host, 'DEVFLOW_FILES_HOST': files,
               'DEVFLOW_PUBLIC_ORIGIN': f'https://{host}{port}', 'DEVFLOW_FILES_ORIGIN': f'https://{files}{port}',
               'DEVFLOW_EDGE_BIND': bind, 'DEVFLOW_EDGE_PORT': port.lstrip(':') or '443',
               'DEVFLOW_TURNSTILE_SITE_KEY': SITE_KEY, 'DEVFLOW_MAIL_HOST': 'smtp.devflow.test',
               'DEVFLOW_MAIL_USERNAME': 'login', 'DEVFLOW_MAIL_FROM': 'DevFlow <no-reply@devflow.test>', **env}
        run = subprocess.run(['docker', 'compose', *(part for name in overlays or OVERLAYS for part in ('-f', name)),
                              '--profile', 'provision', 'config', '--format', 'json'],
                             cwd=ROOT, env=env, text=True, capture_output=True)
        self.assertEqual(run.returncode, 0, run.stderr)
        return json.loads(run.stdout)

    def verify(self, config, *args, authority=True):
        env = {**os.environ, 'SPLIT_SECRETS': str(self.secrets)}
        env.pop('DEVFLOW_REHEARSAL_CA', None)
        if authority:
            env['DEVFLOW_REHEARSAL_CA'] = str(self.folder / 'ca.pem')
        return subprocess.run([sys.executable, VERIFY, *(args or ['--hosted'])], env=env, input=json.dumps(config),
                              text=True, capture_output=True)

    def accept(self, config, *args, **options):
        run = self.verify(config, *args, **options)
        self.assertEqual(run.returncode, 0, run.stderr)

    def reject(self, expected, config, *args, change=None, **options):
        config = copy.deepcopy(config)
        if change:
            change(config['services'], config)
        run = self.verify(config, *args, **options)
        self.assertNotEqual(run.returncode, 0, expected)
        self.assertIn(expected, run.stderr)
        return run


class HostedPolicyTests(Hosted):
    def test_the_profile_passes_alone_with_metrics_and_with_every_feature(self):
        self.accept(self.render())
        self.accept(self.render(*OVERLAYS, *METRICS), '--hosted', '--metrics')
        self.accept(self.render(*OVERLAYS[:3], 'compose.split.github-logs.yml', 'compose.split.github-app.yml', OVERLAYS[3],
                                NOTIFICATION_PUSH_ENABLED='true', DEVFLOW_AI_OFFLINE='false'))

    def test_one_public_port_and_only_on_443(self):
        public = self.render(host='app.devflow.example', files='files.devflow.example', bind='0.0.0.0')
        # Everything is right except that no authority signed for this public name.
        self.reject('certificate is self-signed', public)
        for change in ({'host_ip': '127.0.0.1'}, {'published': '8443'}, {'host_ip': '::'}, {'target': 9000}):
            with self.subTest(change=change):
                self.reject('Unexpected exposure', public,
                            change=lambda services, _: services['web']['ports'][0].update(change))
        port = {'mode': 'ingress', 'host_ip': '127.0.0.1', 'target': 5432, 'published': '5432', 'protocol': 'tcp'}
        for name in public['services']:
            with self.subTest(service=name):
                self.reject('Unexpected exposure', public, change=lambda services, _: services[name].update(
                    ports=(services[name].get('ports') or []) + [port]))
        # A name of this machine stays on this machine.
        self.reject('Unexpected exposure', self.render(bind='0.0.0.0'))

    def test_metrics_stay_private(self):
        config = self.render(*OVERLAYS, *METRICS)
        for name in ('prometheus', 'grafana'):
            self.reject('Unexpected exposure', config, '--hosted', '--metrics',
                        change=lambda services, _: services[name]['ports'][0].update(host_ip='0.0.0.0'))
        self.reject('must be internal', config)  # Only together with --metrics.

    def test_every_demo_part_is_refused_on_a_public_name(self):
        config = self.render()
        inbox = self.render(*OVERLAYS[:2], DEVFLOW_EDGE_HOST='devflow.localhost')['services']['mailpit']
        cases = {
            'Unreviewed network for mailpit': lambda services, _: services.update(mailpit=inbox),
            'Unreviewed setting: auth MAIL_HOST': lambda services, _: services['auth']['environment'].update(MAIL_HOST='mailpit'),
            'mail domain check': lambda services, _: services['auth']['environment'].update(REGISTRATION_MX_CHECK_ENABLED='false'),
            'Turnstile test key': lambda services, _: services['web']['build']['args'].update(
                VITE_TURNSTILE_SITE_KEY='1x00000000000000000000AA'),
            'Made-up CI summaries': lambda services, _: services['ai']['environment'].update(SPLIT_AI_DETERMINISTIC_FIXTURE='true'),
            'Unreviewed setting: auth TURNSTILE_ENABLED': lambda services, _: services['auth']['environment'].update(
                TURNSTILE_ENABLED='false'),
        }
        for expected, change in cases.items():
            with self.subTest(expected=expected):
                self.reject(expected, config, change=change)
        without_mail = self.render(*OVERLAYS[:2], OVERLAYS[3])
        self.reject('', without_mail)

    def test_the_demo_mode_never_serves_a_public_name(self):
        config = self.render(*OVERLAYS[:3], DEVFLOW_EDGE_PORT='8443', DEVFLOW_EDGE_HOST='app.devflow.example')
        self.reject('demo inbox is only for localhost', config, '--web')

    def test_published_turnstile_secret_is_refused_and_not_printed(self):
        config = self.render()
        for secret in ('1x0000000000000000000000000000000AA', '2x0000000000000000000000000000000AA',
                       '3x0000000000000000000000000000000FF'):
            (self.secrets / 'auth_turnstile').write_text(secret + '\n')
            self.assertNotIn(secret, self.reject('Turnstile test secret', config).stderr)
        (self.secrets / 'auth_turnstile').unlink()
        self.reject('auth_turnstile cannot be read', config)

    def test_a_certificate_that_browsers_refuse_is_refused(self):
        config = self.render()
        self.reject('certificate is self-signed', config, authority=False)
        certificate(self.secrets, 'app.devflow.test', 'files.devflow.test')
        self.reject('certificate is self-signed', config)
        certificate(self.secrets, 'app.devflow.test', issuer=self.folder)
        self.reject('another host name', config)
        certificate(self.secrets, 'app.devflow.test', 'files.devflow.test', issuer=self.folder)
        openssl('genpkey', '-algorithm', 'ED25519', '-out', str(self.secrets / 'tls_privkey'))
        self.reject('do not belong together', config)
        (self.secrets / 'tls_fullchain').unlink()
        self.reject('certificate cannot be read', config)

    def test_a_private_authority_never_vouches_for_a_public_name(self):
        certificate(self.secrets, 'app.devflow.example', 'files.devflow.example', issuer=self.folder)
        self.reject('certificate is self-signed',
                    self.render(host='app.devflow.example', files='files.devflow.example', bind='0.0.0.0'))

    def test_a_tunnel_stays_on_loopback_and_only_then_believes_the_visitor_header(self):
        names = {'host': 'app.devflow.example', 'files': 'files.devflow.example'}
        certificate(self.secrets, *names.values())
        config = self.render(*OVERLAYS, 'compose.split.tunnel.yml', **names, DEVFLOW_EDGE_PORT='8443')
        self.accept(config, authority=False)
        self.reject('Unexpected exposure', config, change=lambda services, _: services['web']['ports'][0].update(host_ip='0.0.0.0'))
        self.reject('Unexpected exposure', self.render(**names))  # Loopback without the tunnel file.
        certificate(self.secrets, 'other.devflow.example')
        self.reject('another host name', config)

    def test_files_have_their_own_encrypted_origin(self):
        config = self.render()
        self.reject('storage origin', config, change=lambda services, _: services['board']['environment'].update(
            STORAGE_PUBLIC_ENDPOINT='https://other.devflow.test'))
        self.reject('storage origin', self.render(files='files.app.devflow.test'))
        self.reject('storage origin', self.render(files='app.devflow.test'))
        self.reject('Unreviewed setting', self.render(DEVFLOW_FILES_ORIGIN='http://files.devflow.test'))

    def test_every_service_restarts_bounded_and_pinned(self):
        config = self.render()
        for name, service in config['services'].items():
            with self.subTest(service=name):
                self.reject('restart policy', config, change=lambda services, _: services[name].update(restart='on-failure'))
                self.reject('Image is not pinned', config, change=lambda services, _: services[name].update(image='postgres:17'))
                self.reject('Unbounded log', config, change=lambda services, _: services[name].update(logging=None))
        self.reject('Image is not pinned', self.render(DEVFLOW_RELEASE='latest'))
        self.reject('Image is not pinned', config, change=lambda services, _: services['board'].update(
            image=services['auth']['image']))

    def test_the_memory_caps_fit_the_planned_host(self):
        config = self.render(*OVERLAYS, *METRICS)
        long_running = [service for name, service in config['services'].items() if not name.startswith(('migrate-', 'provision'))]
        self.assertLessEqual(sum(int(service['mem_limit']) for service in long_running), 6400 * 1024 ** 2)  # Of 8192. The rest is for the system,
        # page cache and the one-shot containers of a migration or a backup.


class HostedEnvTests(unittest.TestCase):
    GOOD = {'DEVFLOW_EDGE_HOST': 'app.devflow.io', 'DEVFLOW_FILES_HOST': 'files.devflow.io',
            'DEVFLOW_TURNSTILE_SITE_KEY': SITE_KEY, 'DEVFLOW_MAIL_HOST': 'smtp.devflow.io', 'DEVFLOW_MAIL_USERNAME': 'login',
            'DEVFLOW_MAIL_FROM': 'DevFlow <no-reply@devflow.io>'}

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.state = Path(temp.name)
        subprocess.run(['bash', 'scripts/split/hosted.sh', 'init'], cwd=ROOT, check=True, capture_output=True,
                       env={**os.environ, 'DEVFLOW_HOSTED_STATE': str(self.state)})
        self.secrets = self.state / 'secrets'
        for name in ('auth_turnstile', 'smtp_password', 'tls_fullchain', 'tls_privkey'):
            self.write(name, 'aB3dE5' * 60)

    def write(self, name, value):
        (self.secrets / name).unlink(missing_ok=True)
        (self.secrets / name).write_text(value)

    def run_check(self, *options, **changes):
        settings = {**self.GOOD, **changes}
        (self.state / 'hosted.env').write_text(''.join(f'{key}={value}\n' for key, value in settings.items() if value is not None))
        return subprocess.run([sys.executable, hosted_env.__file__, str(self.state / 'hosted.env'), str(self.secrets), *options],
                              capture_output=True, text=True)

    def test_the_untouched_template_is_refused_for_each_value_to_fill(self):
        run = subprocess.run([sys.executable, hosted_env.__file__, str(hosted_env.TEMPLATE), str(self.secrets)],
                             capture_output=True, text=True)
        self.assertEqual(run.returncode, 1)
        for name in hosted_env.REQUIRED:
            self.assertIn(f'{name}: still the example value', run.stderr)

    def test_complete_settings_pass_and_reach_the_script_unchanged(self):
        run = self.run_check('--emit')
        self.assertEqual(run.returncode, 0, run.stderr)
        emitted = dict(pair.split('=', 1) for pair in run.stdout.rstrip('\0').split('\0'))
        self.assertEqual({key: emitted[key] for key in self.GOOD}, self.GOOD)
        self.assertEqual(emitted['DEVFLOW_METRICS'], '')  # Named, so the calling shell cannot decide it.

    def test_missing_weak_and_example_values_are_named_and_never_printed(self):
        for name, value, expected in (
                ('DEVFLOW_EDGE_HOST', None, 'missing'), ('DEVFLOW_MAIL_FROM', 'x@example.org', 'example value'),
                ('DEVFLOW_EDGE_HOST', 'https://app.devflow.io', 'must be a host name'), ('DEVFLOW_TUNNEL', 'yes', 'true or false'),
                ('DEVFLOW_FILES_HOST', 'files.app.devflow.io', 'must not be'), ('DEVFLOW_EDGE_PORT', '8443', 'uses 443'),
                ('DEVFLOW_TURNSTILE_SITE_KEY', '1x00000000000000000000AA', 'test key'), ('SMTP_KEY', 'canary', 'unknown setting'),
                ('DEVFLOW_MAIL_USERNAME', '$(canary)', 'shell characters'), ('GITHUB_OAUTH_ENABLED', 'true', 'CLIENT_ID: missing'),
                ('DEVFLOW_AI_PROVIDER', 'other', 'must be gemini')):
            with self.subTest(name=name, value=value):
                run = self.run_check(**{name: value})
                self.assertEqual(run.returncode, 1)
                self.assertIn(expected, run.stderr)
                if value not in (None, 'true'):
                    self.assertNotIn(value, run.stdout + run.stderr)
        for name, value, expected in (
                ('auth_turnstile', '1x0000000000000000000000000000000AA', 'test secret'), ('smtp_password', '', 'missing'),
                ('smtp_password', 'aaaaaaaaaaaaaaaa', 'too weak'), ('smtp_password', 'your-smtp-key', 'example value'),
                ('admin', 'short', 'too weak'), ('gitci_key', '', 'missing'), ('auth_turnstile', 'canary words of a note', 'one value')):
            with self.subTest(secret=name, value=value):
                kept = (self.secrets / name).read_text()
                self.write(name, value)
                run = self.run_check('--emit')
                self.write(name, kept)
                self.assertEqual((run.returncode, run.stdout), (1, ''))
                self.assertIn(f'secrets/{name}: ', run.stderr)
                self.assertIn(expected, run.stderr)
                if value:
                    self.assertNotIn(value, run.stderr)

    def test_init_never_replaces_secrets(self):
        run = subprocess.run(['bash', 'scripts/split/hosted.sh', 'init'], cwd=ROOT, capture_output=True, text=True,
                             env={**os.environ, 'DEVFLOW_HOSTED_STATE': str(self.state)})
        self.assertNotEqual(run.returncode, 0)
        self.assertIn('already has secrets', run.stderr)
        self.assertEqual((self.state / 'backup_key').stat().st_mode & 0o077, 0)

    def test_the_template_explains_each_setting(self):
        text = hosted_env.TEMPLATE.read_text()
        for name in hosted_env.read_settings(hosted_env.TEMPLATE)[0]:
            block = text[:text.index(f'\n{name}=')].rpartition('\n\n')[2]
            with self.subTest(name=name):
                for part in ('# Purpose: ', ' Get: ', '# Without'):
                    self.assertIn(part, block)
                self.assertRegex(block, r'# (Required|Optional)')
        for name in (*hosted_env.GENERATED, 'auth_turnstile', 'smtp_password', 'auth_github_client', 'ai_provider_key'):
            self.assertTrue(name in text or name.endswith(('_runtime', '_migration')), name)

    def test_the_script_uses_every_setting_of_the_template(self):
        used = ''.join(path.read_text() for path in (*ROOT.glob('compose.split*.yml'), ROOT / 'scripts/split/hosted.sh',
                                                     ROOT / 'scripts/split/recovery.py'))
        for name in hosted_env.read_settings(hosted_env.TEMPLATE)[0]:
            self.assertIn(name, used)


class WatchTests(unittest.TestCase):
    LINE = '{} [29/Dec/2026:01:00:00 +0000] "GET {} HTTP/2.0" {} 12 {} "curl"\n'

    def test_counts_each_visitor_request_once_and_ignores_streams(self):
        log = (self.LINE.format('203.0.113.9', '/api/v1/boards', 200, 0.1) + self.LINE.format('127.0.0.1', '/f/x', 500, 0.1)
               + self.LINE.format('203.0.113.9', '/ws', 101, 60) + 'nginx: started\n')
        self.assertEqual(hosted_watch.requests(log), [(200, 0.1), (101, None)])

    def test_notices_when_visitors_share_one_private_address(self):
        private = self.LINE.format('172.18.0.1', '/', 200, 0.1)
        self.assertEqual(hosted_watch.visitors(''), (0, False))
        self.assertEqual(hosted_watch.visitors(private * 2), (1, True))
        # 203.0.113.0/24 is a documentation range, which Python also calls private.
        self.assertEqual(hosted_watch.visitors(private + self.LINE.format('8.8.8.8', '/', 200, 0.1)), (2, False))

    def test_thresholds(self):
        self.assertEqual(hosted_watch.error_rate([(500, 0.1)]), 0)  # Too few to be a rate.
        self.assertGreater(hosted_watch.error_rate([(200, 0.1)] * 97 + [(503, 0.1)] * 3), 0.01)
        self.assertEqual(hosted_watch.p95([(200, 0.1)] * 90 + [(200, 5.0)] * 10), 5.0)
        states = [{'Service': 'web', 'State': 'running', 'Health': 'healthy'}, {'Service': 'ai', 'State': 'exited'},
                  {'Service': 'migrate-ai', 'State': 'exited'}, {'Service': 'board', 'State': 'running', 'Health': 'unhealthy'}]
        self.assertEqual(hosted_watch.unhealthy(states), ['ai', 'board'])

    def test_an_error_rate_stops_the_watch(self):
        logs = self.LINE.format('203.0.113.9', '/api/v1/boards', 503, 0.1) * 30
        with mock.patch.object(hosted_watch, 'compose', side_effect=lambda command, *_: logs if command == 'logs' else ''), \
                mock.patch('sys.stdout'), mock.patch('sys.stderr') as error:
            self.assertEqual(hosted_watch.main(0), 1)
        self.assertIn('STOP', ''.join(call.args[0] for call in error.write.call_args_list))


class AttachmentBackupTests(unittest.TestCase):
    class Stack:
        def __init__(self, keys):
            self.keys = keys

        def sql(self, owner, statement):
            assert owner == 'board' and 'READY' in statement
            return '\n'.join(self.keys)

    def archive(self, **files):
        temp = tempfile.NamedTemporaryFile(suffix='.tar')
        self.addCleanup(temp.close)
        with tarfile.open(temp.name, 'w') as archive:
            for name, content in files.items():
                entry = tarfile.TarInfo('./' + name)
                entry.size = len(content)
                archive.addfile(entry, io.BytesIO(content))
        return temp.name

    def test_compares_content_and_finds_attachments_without_a_file(self):
        files = {'devflow-attachments/a/b/xl.meta': b'1', '.minio.sys/config': b'x'}
        facts = recovery.object_facts(self.Stack(['a/b', 'a/lost']), self.archive(**files))
        self.assertEqual((facts['objects'], facts['files'], facts['attachments_without_object']), (1, 1, 1))
        same = recovery.object_facts(self.Stack(['a/b', 'a/lost']), self.archive(**{**files, '.minio.sys/config': b'y'}))
        self.assertEqual(facts, same)
        files['devflow-attachments/a/b/xl.meta'] = b'2'
        self.assertNotEqual(facts, recovery.object_facts(self.Stack(['a/b', 'a/lost']), self.archive(**files)))

    def test_only_the_public_host_covers_attachments(self):
        for files, hosted in (('/x/compose.split.yml', False), ('compose.split.yml:compose.split.hosted.yml', True)):
            with mock.patch.dict(os.environ, COMPOSE_PROJECT_NAME='p', SPLIT_SECRETS='/nowhere', COMPOSE_FILE=files):
                self.assertIs(recovery.Stack().hosted, hosted)


class EdgeFileTests(unittest.TestCase):
    def test_files_pass_only_through_the_reviewed_storage_rules(self):
        conf = (ROOT / 'deploy/split/nginx-files.conf').read_text()
        self.assertEqual(re.findall(r'proxy_pass (\S+);', conf), ['http://127.0.0.1:9000'])
        self.assertEqual(re.findall(r'listen (.+);', conf), ['443 ssl'])
        self.assertIn('nosniff', conf)
        self.assertNotIn('real_ip', conf + (ROOT / 'deploy/split/nginx-tls.conf').read_text())


if __name__ == '__main__':
    unittest.main()
