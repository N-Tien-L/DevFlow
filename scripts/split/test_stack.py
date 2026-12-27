import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]


SECRETS = '/nonexistent'


def verify(config, **env):
    return subprocess.run([sys.executable, Path(__file__).with_name('verify_stack.py')],
                          env={**os.environ, 'SPLIT_SECRETS': SECRETS, **env},
                          input=json.dumps(config), text=True, capture_output=True)


class DeployPolicyTests(unittest.TestCase):
    """Change one setting of the real Compose file at a time."""

    @classmethod
    def setUpClass(cls):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '--profile', 'provision', 'config', '--format', 'json'],
            cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy'},
            text=True, capture_output=True, check=True)
        cls.config = json.loads(rendered.stdout)

    def reject(self, expected, service, **changes):
        config = copy.deepcopy(self.config)
        config['services'][service].update(changes)
        run = verify(config)
        self.assertNotEqual(run.returncode, 0, f'{service} accepted {changes}')
        self.assertIn(expected, run.stderr)

    def test_committed_stack_passes(self):
        run = verify(self.config)
        self.assertEqual(run.returncode, 0, run.stderr)

    def test_rejects_exposed_ports_and_external_networks(self):
        port = [{'target': 5432, 'published': '5432', 'protocol': 'tcp', 'mode': 'ingress'}]
        for service in self.config['services']:
            with self.subTest(service=service):
                self.reject('Unexpected exposure', service, ports=port)
        config = copy.deepcopy(self.config)
        config['networks']['apps']['internal'] = False
        self.assertIn('All split networks must be internal', verify(config).stderr)

    def test_rejects_missing_or_wrong_memory_caps(self):
        for service in self.config['services']:
            with self.subTest(service=service):
                self.reject('memory cap', service, mem_limit=None)
                self.reject('memory cap', service, mem_limit=str(8 * 1024 ** 3))
        self.reject('memory cap', 'board', memswap_limit='-1')

    def test_rejects_an_unreviewed_service(self):
        for limit in ('0', str(128 * 1024 ** 2)):
            with self.subTest(limit=limit):
                config = copy.deepcopy(self.config)
                config['services']['debug'] = {**config['services']['redis'], 'mem_limit': limit}
                self.assertIn('Unreviewed service: debug', verify(config).stderr)

    def test_rejects_permissive_container_policies(self):
        cases = (
            {'privileged': True}, {'pid': 'host'}, {'ipc': 'host'}, {'userns_mode': 'host'},
            {'devices': [{'source': '/dev/kvm', 'target': '/dev/kvm', 'permissions': 'rwm'}]},
            {'volumes_from': ['postgres']}, {'labels': {'note': 'x'}}, {'sysctls': {'net.ipv4.ip_forward': '1'}},
            {'post_start': [{'command': ['true']}]}, {'cap_add': ['SYS_ADMIN']}, {'cap_add': ['NET_BIND_SERVICE']},
            {'security_opt': ['no-new-privileges:true', 'seccomp:unconfined']},
        )
        for change in cases:
            with self.subTest(change=change):
                self.reject('container policy', 'gateway', **change)
        self.reject('container policy', 'postgres', cap_add=['CHOWN', 'SYS_ADMIN'])
        for service in ('gateway', 'auth', 'notification', 'migrate-ai'):
            with self.subTest(read_only=service):
                self.reject('read-only', service, read_only=False)

    def test_accepts_only_reviewed_mounts(self):
        def bind(source, target, read_only=True):
            return {'type': 'bind', 'source': source, 'target': target, 'read_only': read_only}

        reviewed = copy.deepcopy(self.config)
        reviewed['services']['gitci']['volumes'] = [bind(SECRETS + '/smoke-webhook', '/run/secrets/smoke-webhook'),
                                                    bind(SECRETS + '/logs', '/run/ci-logs')]
        run = verify(reviewed)
        self.assertEqual(run.returncode, 0, run.stderr)
        cases = [bind(source, '/mnt') for source in (
            '/', '/var/run/docker.sock', '/etc/shadow', '/root/.ssh', '/home/user/.docker/config.json')]
        cases += [bind(SECRETS + '/logs', '/run/ci-logs', read_only=False),
                  bind(SECRETS + '/logs/../admin', '/run/ci-logs'),
                  bind(SECRETS + '/admin', '/run/ci-logs'),
                  {'type': 'volume', 'source': 'pgdata', 'target': '/data'}]
        for mount in cases:
            with self.subTest(mount=mount):
                self.reject('Unsafe mount', 'gitci', volumes=[mount])

    def test_rejects_named_volumes_that_reach_the_host(self):
        for options in ({'driver_opts': {'type': 'none', 'o': 'bind', 'device': '/etc'}}, {'driver': 'custom'},
                        {'external': True, 'name': 'other_pgdata'}, {'name': 'other_pgdata'}):
            with self.subTest(options=options):
                config = copy.deepcopy(self.config)
                config['volumes']['pgdata'].update(options)
                self.assertIn('Unreviewed volume', verify(config).stderr)

    def test_rejects_secrets_read_from_elsewhere(self):
        for definition in ({'file': '/etc/shadow'}, {'environment': 'ADMIN'}):
            with self.subTest(definition=definition):
                config = copy.deepcopy(self.config)
                config['secrets']['admin'] = definition
                self.assertIn('Unreviewed secret source', verify(config).stderr)

    def test_compose_passes_each_deploy_setting_to_one_service(self):
        settings = {'DEVFLOW_SPLIT_TRUSTED_PROXIES': r'172\.20\.0\.5', 'GITCI_PUBLIC_BASE_URL': 'https://app.example.com'}
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', 'config', '--format', 'json'], cwd=ROOT,
            env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy', **settings},
            text=True, capture_output=True, check=True)
        services = json.loads(rendered.stdout)['services']
        for key, service in (('DEVFLOW_SPLIT_TRUSTED_PROXIES', 'gateway'), ('GITCI_PUBLIC_BASE_URL', 'gitci')):
            self.assertEqual({name: s['environment'][key] for name, s in services.items()
                              if key in (s.get('environment') or {})}, {service: settings[key]})

    def test_accepts_a_public_origin_and_one_trusted_proxy(self):
        config = copy.deepcopy(self.config)
        config['services']['gitci']['environment']['GITCI_PUBLIC_BASE_URL'] = 'https://app.example.com:8443'
        config['services']['gateway']['environment']['DEVFLOW_SPLIT_TRUSTED_PROXIES'] = r'172\.20\.0\.5'
        self.assertEqual(verify(config).returncode, 0, verify(config).stderr)

    def test_rejects_unsafe_origins_and_proxies(self):
        cases = [('gitci', 'GITCI_PUBLIC_BASE_URL', origin) for origin in (
            'http://app.example.com', 'https://localhost', 'https://127.0.0.1', 'https://app..example.com',
            'https://app.example.com:99999', 'https://app.example.com:', 'https://app.example.com/path',
            'https://app.example.com:443/x.app.example.com', 'https://app.example.com:x@app.example.com',
            'https://app.example.com:\u0664\u0664\u0663', 'https://' + 'a' * 64, 'https://' + 'a' * 64 + '.example.com')]
        cases += [('ai', 'GITCI_PUBLIC_BASE_URL', 'https://app.example.com'),
                  ('auth', 'DEVFLOW_SPLIT_TRUSTED_PROXIES', r'172\.20\.0\.5')]
        cases += [('gateway', 'DEVFLOW_SPLIT_TRUSTED_PROXIES', proxy) for proxy in (
            '.*', '172.20.0.5', r'172\.20\.0\.\d+', r'172\.20\.0\.5|.*', r'300\.20\.0\.5',
            '172\\.20\\.0\\.\u0665')]
        for service, key, value in cases:
            with self.subTest(service=service, value=value):
                config = copy.deepcopy(self.config)
                config['services'][service].setdefault('environment', {})[key] = value
                self.assertIn('Unreviewed setting', verify(config).stderr)

    def test_checks_the_auth_settings_and_secret_files(self):
        config = copy.deepcopy(self.config)
        auth = config['services']['auth']
        auth['environment'].update({'FRONTEND_BASE_URL': 'https://app.example.com', 'GITHUB_OAUTH_ENABLED': 'true',
                                    'GITHUB_OAUTH_CLIENT_ID': 'Iv1.0123456789abcdef',
                                    'DEVFLOW_MOBILE_TURNSTILE_HOSTNAME': 'app.example.com'})
        self.assertEqual(verify(config).returncode, 0, verify(config).stderr)
        for key, value in (('FRONTEND_BASE_URL', ''), ('FRONTEND_BASE_URL', 'http://localhost:5173'),
                           ('TURNSTILE_ENABLED', 'false'), ('GITHUB_OAUTH_ENABLED', 'yes'),
                           ('TURNSTILE_SITEVERIFY_URL', 'https://app.example.com'),
                           ('GITHUB_OAUTH_CLIENT_SECRET', 'synthetic'), ('DEVFLOW_AUTH_MFA_KEYS', 'synthetic'),
                           ('SPRING_CONFIG_IMPORT', 'configtree:/tmp/'),
                           ('DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE', '/run/secrets/internal_hmac')):
            with self.subTest(key=key, value=value):
                changed = copy.deepcopy(self.config)
                changed['services']['auth']['environment'][key] = value
                self.assertIn('Unreviewed setting', verify(changed).stderr)
        for key in ('FRONTEND_BASE_URL', 'TURNSTILE_ENABLED', 'SPRING_CONFIG_IMPORT', 'DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE'):
            with self.subTest(wrong_service=key):
                changed = copy.deepcopy(self.config)
                changed['services']['ai']['environment'][key] = self.config['services']['auth']['environment'][key]
                self.assertIn('Unreviewed setting', verify(changed).stderr)
        config = copy.deepcopy(self.config)
        config['services']['auth']['environment']['TURNSTILE_ENABLED'] = 'false'
        self.assertIn('Unreviewed setting', verify(config, SPLIT_REHEARSAL='1').stderr)
        for project, refused in (('split-recovery-0123abcd', True), ('split-gate-a-0123abcd', False)):
            config['name'] = project
            for name, volume in config['volumes'].items():
                volume['name'] = f'{project}_{name}'
            run = verify(config)
            self.assertEqual('Unreviewed setting: auth TURNSTILE_ENABLED' in run.stderr, refused, run.stderr)
            self.assertEqual(run.returncode != 0, refused, run.stderr)
        config = copy.deepcopy(self.config)
        next(secret for secret in config['services']['auth']['secrets']
             if secret['source'] == 'auth_turnstile')['target'] = 'auth-config/devflow.turnstile.enabled'
        self.assertIn('Unexpected secrets for auth', verify(config).stderr)
        for service in self.config['services']:
            for source in ('auth_jwt_private', 'auth_mfa_keys'):
                with self.subTest(service=service, source=source):
                    changed = copy.deepcopy(self.config)
                    changed['services'][service].setdefault('secrets', []).append(
                        {'source': source, 'target': '/run/secrets/extra'})
                    self.assertIn(f'Unexpected secrets for {service}', verify(changed).stderr)

    def test_rejects_a_password_file_that_points_to_another_secret(self):
        for service, definition in self.config['services'].items():
            for key in definition.get('environment') or {}:
                if key.endswith('_FILE'):
                    with self.subTest(service=service, key=key):
                        changed = copy.deepcopy(self.config)
                        changed['services'][service]['environment'][key] = '/run/secrets/db_password'
                        self.assertIn(f'Unreviewed setting: {service} {key}', verify(changed).stderr)

    def test_rejects_a_moved_secret_without_printing_its_target(self):
        for target in ('/run/secrets//etc/rabbitmq/conf.d/90-user.conf', '/tmp/synthetic-credential'):
            with self.subTest(target=target):
                changed = copy.deepcopy(self.config)
                changed['services']['rabbitmq']['secrets'][0]['target'] = target
                run = verify(changed)
                self.assertIn('Unexpected secrets for rabbitmq', run.stderr)
                self.assertNotIn(target, run.stderr)

    def test_rejects_unreviewed_settings_without_printing_them(self):
        value = 'synthetic-credential'
        cases = [('ai', {'environment': {name: value}}) for name in (
            'DB_PASSWORD', 'SPLIT_OPERATOR_REPLAY_TOKEN', 'OPENAI_API_KEY', 'DATABASE_URL', 'REDISCLI_AUTH',
            'DB_PASSWORD_FILE')]
        cases += [('auth', {'environment': {'REDIS_HOST': f'redis://user:{value}@redis'}}),
                  ('auth', {'environment': {'REDIS_HOST': 'a' * 64}}),
                  ('gitci', {'environment': {'GITCI_PUBLIC_BASE_URL': f'https://user:{value}@app.example.com'}}),
                  ('gitci', {'environment': {'GITCI_PUBLIC_BASE_URL': f'https://app.example.com/?token={value}'}}),
                  ('ai', {'build': {'args': {'TOKEN': value}}}),
                  ('rabbitmq', {'command': ['--password=' + value]}),
                  ('redis', {'healthcheck': {'test': ['CMD', 'redis-cli', '-a', value, 'ping']}}),
                  ('provision', {'entrypoint': ['sh', '-c', value]})]
        for service, change in cases:
            with self.subTest(service=service, change=change):
                config = copy.deepcopy(self.config)
                config['services'][service].update(change)
                run = verify(config)
                self.assertIn('Unreviewed setting', run.stderr)
                self.assertNotIn(value, run.stderr)


class StackTests(unittest.TestCase):
    def test_gateway_cannot_join_data_network(self):
        service = {'networks': {'apps': {}, 'data': {}}, 'mem_limit': 128,
                   'cap_drop': ['ALL'], 'security_opt': ['no-new-privileges:true']}
        config = {'networks': {'apps': {'internal': True}, 'data': {'internal': True}},
                  'services': {'gateway': service}}
        run = subprocess.run([sys.executable, Path(__file__).with_name('verify_stack.py')],
                             input=json.dumps(config), text=True, capture_output=True)
        self.assertNotEqual(run.returncode, 0)
        self.assertIn('Gateway must only join the apps network', run.stderr)

    def test_provision_requires_exclusive_profile(self):
        for profiles in (None, [], ['other'], ['provision', 'other']):
            with self.subTest(profiles=profiles):
                service = {'mem_limit': 128, 'cap_drop': ['ALL'],
                           'security_opt': ['no-new-privileges:true']}
                if profiles is not None:
                    service['profiles'] = profiles
                config = {'networks': {}, 'services': {'provision': service}}
                run = subprocess.run([sys.executable, Path(__file__).with_name('verify_stack.py')],
                                     input=json.dumps(config), text=True, capture_output=True)
                self.assertNotEqual(run.returncode, 0)
                self.assertIn('Provision requires the provision profile exclusively', run.stderr)
