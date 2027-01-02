import copy
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


SECRETS = '/nonexistent'


def verify(config, *args, **env):
    return subprocess.run([sys.executable, Path(__file__).with_name('verify_stack.py'), *args],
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
        settings = {'DEVFLOW_SPLIT_TRUSTED_PROXIES': r'172\.20\.0\.5', 'GITCI_PUBLIC_BASE_URL': 'https://app.example.com',
                    'MCP_APPROVED_USERS': '*', 'DEVFLOW_GITCI_RESOLUTIONS_ENABLED': 'true',
                    'DEVFLOW_GITCI_EVIDENCE_ENABLED': 'true'}
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', 'config', '--format', 'json'], cwd=ROOT,
            env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy', **settings},
            text=True, capture_output=True, check=True)
        services = json.loads(rendered.stdout)['services']
        for key, service in (('DEVFLOW_SPLIT_TRUSTED_PROXIES', 'gateway'), ('GITCI_PUBLIC_BASE_URL', 'gitci'),
                             ('MCP_APPROVED_USERS', 'auth'), ('DEVFLOW_GITCI_RESOLUTIONS_ENABLED', 'gitci'),
                             ('DEVFLOW_GITCI_EVIDENCE_ENABLED', 'gitci')):
            self.assertEqual({name: s['environment'][key] for name, s in services.items()
                              if key in (s.get('environment') or {})}, {service: settings[key]})

    def test_the_memory_and_the_evidence_of_failures_are_off_and_belong_to_gitci(self):
        for key in ('DEVFLOW_GITCI_RESOLUTIONS_ENABLED', 'DEVFLOW_GITCI_EVIDENCE_ENABLED'):
            self.assertEqual({'gitci': 'false'}, {name: s['environment'][key] for name, s in self.config['services'].items()
                                                  if key in (s.get('environment') or {})})
            for service, value, reviewed in (('gitci', 'true', True), ('gitci', '', False), ('gitci', 'yes', False),
                                             ('gitci', 'TRUE', False), ('ai', 'true', False), ('gateway', 'false', False)):
                with self.subTest(service=service, value=value):
                    config = copy.deepcopy(self.config)
                    config['services'][service].setdefault('environment', {})[key] = value
                    run = verify(config)
                    self.assertEqual(reviewed, run.returncode == 0, run.stderr)
                    if not reviewed:
                        self.assertIn(f'Unreviewed setting: {service} {key}', run.stderr)

    def test_the_log_overlay_mounts_one_folder_read_only(self):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '-f', 'compose.split.local-logs.yml', '--profile',
             'provision', 'config', '--format', 'json'], cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy'},
            text=True, capture_output=True, check=True)
        config = json.loads(rendered.stdout)
        mounts = [(m['source'], m['target'], m.get('read_only')) for m in config['services']['gitci']['volumes']]
        self.assertEqual([(f'{SECRETS}/logs', '/run/ci-logs', True)], mounts)
        self.assertEqual(verify(config).returncode, 0, verify(config).stderr)

    def test_mcp_lets_nobody_in_until_the_owner_names_accounts(self):
        first, second = '0b8f3c1e-52aa-4f0e-9d0e-2f1f2a6f1c11', 'b1e9b6a2-7f0c-4a63-8a55-0d9b1f0f7e22'
        self.assertEqual('', self.config['services']['auth']['environment']['MCP_APPROVED_USERS'])
        for value, reviewed in (('', True), ('*', True), (first, True), (f'{first},{second}', True),
                                (f' {first.upper()} , {second} ', True), (' * ', True),
                                ('everybody', False), (f'{first},*', False), (f'{first},', False), ('synthetic', False)):
            with self.subTest(value=value):
                config = copy.deepcopy(self.config)
                config['services']['auth']['environment']['MCP_APPROVED_USERS'] = value
                run = verify(config)
                self.assertEqual(reviewed, run.returncode == 0, run.stderr)
                if not reviewed:
                    self.assertIn('Unreviewed setting: auth MCP_APPROVED_USERS', run.stderr)
                    self.assertNotIn(value, run.stderr)
        config = copy.deepcopy(self.config)
        config['services']['ai']['environment']['MCP_APPROVED_USERS'] = '*'
        self.assertIn('Unreviewed setting: ai MCP_APPROVED_USERS', verify(config).stderr)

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

    def test_auth_differs_from_the_image_only_in_its_heap_share(self):
        """Compose replaces the whole entrypoint, so a flag that the image gains later must come here too."""
        image = re.search(r'^ENTRYPOINT (\[.*\])$', ROOT.joinpath('backend/Dockerfile.split').read_text(encoding='utf-8'),
                          re.MULTILINE).group(1)
        self.assertIn('MaxRAMPercentage=50', image)
        self.assertEqual(json.loads(image.replace('MaxRAMPercentage=50', 'MaxRAMPercentage=35')),
                         self.config['services']['auth']['entrypoint'])
        self.reject('Unreviewed setting: auth entrypoint', 'auth', entrypoint=['sh'])
        self.reject('Unreviewed setting: board entrypoint', 'board', entrypoint=['sh'])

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


class MetricsOverlayTests(unittest.TestCase):
    """The monitoring overlay is opt-in: two loopback ports, bounded retention, and no change to the other services."""

    @staticmethod
    def render(*overlays, **env):
        files = [value for name in ('compose.split.yml', 'compose.split.web.yml', *overlays) for value in ('-f', name)]
        rendered = subprocess.run(
            ['docker', 'compose', *files, '--profile', 'provision', 'config', '--format', 'json'],
            cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy', **env},
            text=True, capture_output=True, check=True)
        return json.loads(rendered.stdout)

    @classmethod
    def setUpClass(cls):
        cls.default = cls.render()
        cls.config = cls.render('compose.split.metrics.yml')

    def reject(self, expected, change):
        config = copy.deepcopy(self.config)
        change(config)
        run = verify(config, '--web', '--metrics')
        self.assertNotEqual(run.returncode, 0, expected)
        self.assertIn(expected, run.stderr)

    def test_committed_overlay_passes_only_when_asked_for(self):
        run = verify(self.config, '--web', '--metrics')
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn('All split networks must be internal', verify(self.config, '--web').stderr)
        self.assertIn('Missing split service', verify(self.default, '--web', '--metrics').stderr)

    def test_default_stack_is_unchanged(self):
        added = {'services': {'prometheus', 'grafana'}, 'networks': {'monitor'}, 'volumes': {'promdata'},
                 'secrets': {'grafana_admin_password'}}
        for section, names in added.items():
            with self.subTest(section=section):
                self.assertEqual(set(self.config[section]) - set(self.default[section]), names)
                self.assertEqual({name: self.config[section][name] for name in self.default[section]},
                                 self.default[section])

    def test_publishes_two_configurable_loopback_ports(self):
        services = self.config['services']
        self.assertEqual([(p['host_ip'], p['published']) for p in services['prometheus']['ports']],
                         [('127.0.0.1', '9090')])
        self.assertEqual([(p['host_ip'], p['published']) for p in services['grafana']['ports']],
                         [('127.0.0.1', '3001')])
        moved = self.render('compose.split.metrics.yml', DEVFLOW_PROMETHEUS_PORT='19090',
                            DEVFLOW_GRAFANA_PORT='13001')
        self.assertEqual(moved['services']['prometheus']['ports'][0]['published'], '19090')
        self.assertEqual(moved['services']['grafana']['ports'][0]['published'], '13001')
        self.assertEqual(verify(moved, '--web', '--metrics').returncode, 0)
        for name in ('prometheus', 'grafana'):
            with self.subTest(service=name):
                self.reject('Unexpected exposure',
                            lambda c: c['services'][name]['ports'][0].update(host_ip='0.0.0.0'))

    def test_retention_is_bounded_by_time_and_size(self):
        command = self.config['services']['prometheus']['command']
        self.assertIn('--storage.tsdb.retention.time=24h', command)
        self.assertIn('--storage.tsdb.retention.size=256MB', command)
        for flag in command:
            with self.subTest(without=flag):
                self.reject('Unreviewed setting: prometheus command',
                            lambda c: c['services']['prometheus']['command'].remove(flag))

    def test_monitoring_reaches_no_database_and_no_internet(self):
        services, networks = self.config['services'], self.config['networks']
        self.assertEqual(set(services['prometheus']['networks']), {'apps', 'monitor'})
        self.assertEqual(set(services['grafana']['networks']), {'monitor'})
        self.assertEqual(networks['monitor']['driver_opts'], {'com.docker.network.bridge.enable_ip_masquerade': 'false'})
        for name, network in (('prometheus', 'data'), ('prometheus', 'egress'), ('grafana', 'apps'),
                              ('grafana', 'data'), ('auth', 'monitor'), ('postgres', 'monitor')):
            with self.subTest(service=name, network=network):
                self.reject('network', lambda c: c['services'][name]['networks'].update({network: None}))
        self.reject('Unreviewed network: monitor', lambda c: c['networks']['monitor'].pop('driver_opts'))

    def test_grafana_password_comes_from_a_generated_file_only(self):
        grafana = self.config['services']['grafana']
        self.assertEqual(grafana['environment']['GF_SECURITY_ADMIN_PASSWORD__FILE'],
                         '/run/secrets/grafana_admin_password')
        self.reject('Unreviewed setting: grafana GF_SECURITY_ADMIN_PASSWORD',
                    lambda c: c['services']['grafana']['environment'].update(GF_SECURITY_ADMIN_PASSWORD='admin'))
        self.reject('Unreviewed setting: grafana GF_AUTH_ANONYMOUS_ENABLED',
                    lambda c: c['services']['grafana']['environment'].update(GF_AUTH_ANONYMOUS_ENABLED='true'))
        with tempfile.TemporaryDirectory() as directory:
            script = 'source scripts/split/auth_secrets.sh; add_grafana_secret "$1"'
            subprocess.run(['bash', '-euc', script, '-', directory], cwd=ROOT, check=True)
            secret = Path(directory, 'grafana_admin_password')
            first = secret.read_text().strip()
            self.assertRegex(first, r'^[0-9a-f]{32,}$')
            subprocess.run(['bash', '-euc', script, '-', directory], cwd=ROOT, check=True)
            self.assertEqual(secret.read_text().strip(), first)

    def test_every_service_is_scraped_on_its_management_port(self):
        text = (ROOT / 'infra/split/prometheus.yml').read_text()
        jobs = re.findall(r'job_name: (\S+)', text)
        self.assertEqual(sorted(jobs), sorted(['gateway', 'auth', 'board', 'gitci', 'ai', 'notification']))
        self.assertEqual(re.findall(r'targets: \["([^"]+)"\]', text), [f'{job}:8081' for job in jobs])
        self.assertEqual(text.count('metrics_path: /actuator/prometheus'), len(jobs))

    def test_dashboard_covers_each_service(self):
        board = json.loads((ROOT / 'infra/split/grafana/devflow-split.json').read_text())
        queries = ' '.join(target['expr'] for panel in board['panels'] for target in panel.get('targets', []))
        for needed in ('up{', 'http_server_requests_seconds_count', 'http_server_requests_seconds_bucket',
                       'status=~"5.."', 'hikaricp_connections_active', 'jvm_memory_used_bytes',
                       'devflow_split_delivery_total', 'outcome="quarantined"', 'devflow_gitci_ci_outbox_depth',
                       'devflow_board_attachment_cleanup_pending', 'devflow_split_ai_jobs_uncertain'):
            with self.subTest(metric=needed):
                self.assertIn(needed, queries)

    def test_dashboard_asks_only_for_meters_that_the_split_writes(self):
        # Classes that only the monolith creates have more devflow meters. A panel for one of those stays empty.
        gitci = 'gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiRetentionJobs.java'
        relay = 'split/web/io/devflow/split/RealtimeRelay.java'
        broker = 'split/transport/io/devflow/split/BrokerLoop.java'
        metrics = 'ai-impl/src/main/java/io/devflow/ai/internal/llm/AiMetrics.java'
        writers = {
            'devflow_ai_project_ask_total':
                ('devflow.ai.project_ask', 'ai-impl/src/main/java/io/devflow/ai/internal/ask/ProjectAskService.java'),
            'devflow_ai_requests_total': ('devflow.ai.requests', metrics),
            'devflow_ai_tokens_total': ('devflow.ai.tokens', metrics),
            'devflow_ai_request_latency_seconds_bucket': ('devflow.ai.request.latency', metrics),
            'devflow_ai_request_latency_seconds_sum': ('devflow.ai.request.latency', metrics),
            'devflow_ai_request_latency_seconds_count': ('devflow.ai.request.latency', metrics),
            'devflow_board_attachment_cleanup_pending':
                ('devflow.board.attachment_cleanup.pending',
                 'board-impl/src/main/java/io/devflow/board/internal/TaskAttachmentMetrics.java'),
            'devflow_gitci_outbox_depth': ('devflow.gitci.outbox.depth', gitci),
            'devflow_gitci_outbox_oldest_pending_seconds': ('devflow.gitci.outbox.oldest.pending.seconds', gitci),
            'devflow_gitci_ci_outbox_depth': ('devflow.gitci.ci.outbox.depth', gitci),
            'devflow_gitci_ci_outbox_oldest_seconds': ('devflow.gitci.ci.outbox.oldest.seconds', gitci),
            'devflow_split_ai_jobs_uncertain':
                ('devflow.split.ai.jobs.uncertain', 'service-ai/src/main/java/io/devflow/split/AiSummaryWorker.java'),
            'devflow_split_broker_reconnects_total': ('devflow.split.broker.reconnects', broker),
            'devflow_split_delivery_total': ('devflow.split.delivery', broker),
            'devflow_split_realtime_sender_dropped_total': ('devflow.split.realtime.sender.dropped', relay),
            'devflow_split_realtime_dropped_total':
                ('METRIC + "dropped"', 'gateway/src/main/java/io/devflow/split/ws/StompSessions.java'),
        }
        asked = set(re.findall(r'\bdevflow_\w+', (ROOT / 'infra/split/grafana/devflow-split.json').read_text()))
        self.assertEqual(asked, set(writers))
        for metric, (name, source) in writers.items():
            with self.subTest(metric=metric):
                self.assertIn(name, (ROOT / 'backend' / source).read_text())

    def test_dashboard_latency_leaves_out_the_open_streams(self):
        board = json.loads((ROOT / 'infra/split/grafana/devflow-split.json').read_text())
        [panel] = [panel for panel in board['panels'] if panel['title'].startswith('p95 latency')]
        # An MCP or chat stream is one request for as long as it stays open, so it would be the p95.
        self.assertIn('uri!~"/sse|/internal/ai/chat/.*"', panel['targets'][0]['expr'])

    def test_demo_starts_it_only_on_request_and_always_takes_it_down(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory, 'docker.log')
            docker = Path(directory, 'docker')
            docker.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >> "$DOCKER_LOG"\n')
            docker.chmod(0o755)
            env = {**os.environ, 'PATH': f'{directory}:{os.environ["PATH"]}', 'DOCKER_LOG': str(log),
                   'DEVFLOW_DEMO_STATE': directory}
            env.pop('DEVFLOW_METRICS', None)

            def calls(command, **extra):
                log.write_text('')
                subprocess.run(['bash', 'scripts/split/demo.sh', command], cwd=ROOT, env={**env, **extra},
                               check=True, capture_output=True)
                return log.read_text()

            self.assertNotIn('compose.split.metrics.yml', calls('status'))
            self.assertIn('-f compose.split.metrics.yml', calls('status', DEVFLOW_METRICS='true'))
            for extra in ({}, {'DEVFLOW_METRICS': 'true'}):
                with self.subTest(extra=extra):
                    down = calls('stop', **extra)
                    self.assertEqual(down.count('-f compose.split.metrics.yml'), 1)
                    self.assertIn('down --remove-orphans', down)


class WebPolicyTests(unittest.TestCase):
    """The web overlay opens two loopback ports and one way out. Nothing else may change."""

    @classmethod
    def setUpClass(cls):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '-f', 'compose.split.web.yml', '--profile', 'provision',
             'config', '--format', 'json'],
            cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy'},
            text=True, capture_output=True, check=True)
        cls.config = json.loads(rendered.stdout)

    def changed(self, change):
        config = copy.deepcopy(self.config)
        change(config)
        return config

    def reject(self, expected, change):
        run = verify(self.changed(change), '--web')
        self.assertNotEqual(run.returncode, 0, expected)
        self.assertIn(expected, run.stderr)

    def service(self, expected, name, **changes):
        with self.subTest(service=name, changes=changes):
            self.reject(expected, lambda config: config['services'][name].update(changes))

    def test_only_ai_can_get_internet_access_and_not_by_default(self):
        self.assertIs(self.config['networks']['ai-egress'].get('internal'), True)
        self.assertEqual([name for name, s in self.config['services'].items() if 'ai-egress' in s['networks']], ['ai'])
        opened = self.changed(lambda config: config['networks']['ai-egress'].pop('internal'))
        self.assertEqual(verify(opened, '--web').returncode, 0, verify(opened, '--web').stderr)
        for name in ('auth', 'gateway', 'board'):
            with self.subTest(joins=name):
                changed = self.changed(lambda c: c['services'][name]['networks'].update({'ai-egress': None}))
                self.assertNotEqual(verify(changed, '--web').returncode, 0)
        self.reject('Unreviewed network for ai',
                    lambda config: config['services']['ai']['networks'].update({'egress': None}))
        for change in ({'driver_opts': {'com.docker.network.bridge.enable_ip_masquerade': 'true'}},
                       {'ipam': {'config': [{'subnet': '10.9.0.0/24'}]}}, {'external': True}):
            with self.subTest(change=change):
                self.reject('Unreviewed network: ai-egress',
                            lambda config: config['networks']['ai-egress'].update(change))

    def test_operator_opens_ai_egress_with_one_setting(self):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '-f', 'compose.split.web.yml', 'config', '--format',
             'json'], cwd=ROOT, text=True, capture_output=True, check=True,
            env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy',
                 'DEVFLOW_AI_OFFLINE': 'false'})
        self.assertFalse(json.loads(rendered.stdout)['networks']['ai-egress'].get('internal'))

    def test_provider_key_reaches_ai_only_as_a_secret_file(self):
        key = {'source': 'ai_provider_key', 'target': '/run/secrets/ai_provider_key'}
        self.assertIn(key, [{**s, 'target': s['target'] if s['target'].startswith('/') else '/run/secrets/' + s['target']}
                            for s in self.config['services']['ai']['secrets']])
        self.reject('Unexpected secrets for auth', lambda config: config['services']['auth']['secrets'].append(key))
        for name in ('GEMINI_API_KEY', 'OPENAI_API_KEY', 'DEVFLOW_AI_GEMINI_APIKEY'):
            with self.subTest(setting=name):
                self.reject(f'Unreviewed setting: ai {name}',
                            lambda config: config['services']['ai']['environment'].update({name: 'synthetic'}))
        for service, value in (('ai', 'other'), ('auth', 'gemini')):
            with self.subTest(provider=value, service=service):
                self.reject(f'Unreviewed setting: {service} AI_PROVIDER',
                            lambda config: config['services'][service]['environment'].update({'AI_PROVIDER': value}))

    def test_ai_switches_have_their_defaults_and_only_ai_has_them(self):
        for key, default in (('DEVFLOW_AI_OUTCOMES_ENABLED', 'false'), ('DEVFLOW_AI_AUTO_ANALYSIS_ENABLED', 'false'),
                             ('DEVFLOW_AI_CI_LEVELS_ENABLED', 'false'),
                             ('DEVFLOW_AI_PROJECT_ASK_ENABLED', 'true'), ('DEVFLOW_AI_TASK_HELP_ENABLED', 'true'),
                             ('DEVFLOW_AI_PLANNING_ENABLED', 'true'), ('DEVFLOW_AI_RISK_LABELS_ENABLED', 'false')):
            self.assertEqual(default, self.config['services']['ai']['environment'][key])
            for service, value in (('ai', 'yes'), ('ai', ''), ('gitci', 'true'), ('gateway', 'false')):
                with self.subTest(key=key, service=service, value=value):
                    self.reject(f'Unreviewed setting: {service} {key}',
                                lambda config: config['services'][service]['environment'].update({key: value}))

    def test_the_deadline_scan_has_only_the_two_settings_of_the_monolith(self):
        environment = self.config['services']['ai']['environment']
        self.assertEqual(('true', '0 15 * * * *'),
                         (environment['AI_RISK_SCAN_ENABLED'], environment['AI_RISK_SCAN_CRON']))
        for service, key, value in (('ai', 'AI_RISK_SCAN_CRON', 'postgres://user:synthetic@host'),
                                    ('ai', 'AI_RISK_SCAN_CRON', '* * * * *'), ('ai', 'AI_RISK_SCAN_ENABLED', 'yes'),
                                    ('board', 'AI_RISK_SCAN_ENABLED', 'true'), ('gitci', 'AI_RISK_SCAN_CRON', '0 15 * * * *')):
            with self.subTest(service=service, value=value):
                self.reject(f'Unreviewed setting: {service} {key}',
                            lambda config: config['services'][service]['environment'].update({key: value}))
        for value, reviewed in (('*/30 * * * * *', True), ('0 0 9 * * MON-FRI', True), ('0 0 9 ? JAN,JUL *', True),
                                ('0 0 9 * * WORKDAYS', False), ('0 0 9 * * secret', False)):
            with self.subTest(cron=value):
                config = copy.deepcopy(self.config)
                config['services']['ai']['environment']['AI_RISK_SCAN_CRON'] = value
                self.assertEqual(reviewed, verify(config, '--web').returncode == 0)

    def test_chat_has_only_a_default_time_zone_and_a_history_switch(self):
        environment = self.config['services']['ai']['environment']
        self.assertEqual(('UTC', 'true'), (environment['AI_DEFAULT_TIME_ZONE'], environment['AI_CHAT_HISTORY_ENABLED']))
        for service, key, value in (('ai', 'AI_DEFAULT_TIME_ZONE', 'postgres://user:synthetic@host'),
                                    ('ai', 'AI_DEFAULT_TIME_ZONE', ''), ('ai', 'AI_DEFAULT_TIME_ZONE', 'secret'),
                                    ('board', 'AI_DEFAULT_TIME_ZONE', 'UTC'), ('ai', 'AI_CHAT_HISTORY_ENABLED', 'yes'),
                                    ('gateway', 'AI_CHAT_HISTORY_ENABLED', 'true')):
            with self.subTest(service=service, key=key, value=value):
                self.reject(f'Unreviewed setting: {service} {key}',
                            lambda config: config['services'][service]['environment'].update({key: value}))
        for key, value in (('AI_DEFAULT_TIME_ZONE', 'Asia/Ho_Chi_Minh'), ('AI_CHAT_HISTORY_ENABLED', 'false')):
            with self.subTest(allowed=value):
                config = copy.deepcopy(self.config)
                config['services']['ai']['environment'][key] = value
                self.assertEqual(verify(config, '--web').returncode, 0)

    def test_deadline_digest_has_only_a_switch_and_the_default_time_zone(self):
        environment = self.config['services']['notification']['environment']
        self.assertEqual(('UTC', 'true'),
                         (environment['AI_DEFAULT_TIME_ZONE'], environment['NOTIFICATION_DEADLINE_DIGEST_ENABLED']))
        for service, key, value in (('notification', 'AI_DEFAULT_TIME_ZONE', 'secret'),
                                    ('notification', 'NOTIFICATION_DEADLINE_DIGEST_ENABLED', 'yes'),
                                    ('ai', 'NOTIFICATION_DEADLINE_DIGEST_ENABLED', 'true')):
            with self.subTest(service=service, key=key):
                self.reject(f'Unreviewed setting: {service} {key}',
                            lambda config: config['services'][service]['environment'].update({key: value}))
        config = copy.deepcopy(self.config)
        config['services']['notification']['environment'].update(
            {'AI_DEFAULT_TIME_ZONE': 'Asia/Ho_Chi_Minh', 'NOTIFICATION_DEADLINE_DIGEST_ENABLED': 'false'})
        self.assertEqual(verify(config, '--web').returncode, 0)

    def test_committed_overlay_passes_only_in_web_mode(self):
        run = verify(self.config, '--web')
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertNotEqual(verify(self.config).returncode, 0)

    def test_web_mode_needs_its_own_services(self):
        for name in ('web', 'mailpit', 'minio'):
            self.reject('Missing split service', lambda config: config['services'].pop(name))

    def test_inbox_publishes_its_page_only_and_only_on_loopback(self):
        port = {'mode': 'ingress', 'target': 8025, 'published': '8026', 'protocol': 'tcp', 'host_ip': '127.0.0.1'}
        for change in ({'host_ip': '0.0.0.0'}, {'target': 1025}, {'target': 443}):
            self.service('Unexpected exposure', 'mailpit', ports=[{**port, **change}])
        self.service('Unexpected exposure', 'mailpit', ports=[port, {**port, 'target': 1025, 'published': '1026'}])

    def test_only_web_publishes_and_only_on_loopback(self):
        port = {'mode': 'ingress', 'target': 443, 'published': '8443', 'protocol': 'tcp', 'host_ip': '127.0.0.1'}
        for change in ({'host_ip': '0.0.0.0'}, {'host_ip': '192.168.1.5'}, {'target': 80}, {'protocol': 'udp'}):
            self.service('Unexpected exposure', 'web', ports=[{**port, **change}])
        self.service('Unexpected exposure', 'web', ports=[{k: v for k, v in port.items() if k != 'host_ip'}])
        self.service('Unexpected exposure', 'web', ports=[port, {**port, 'published': '8444'}])
        for name in ('gateway', 'auth', 'postgres', 'rabbitmq'):
            self.service('Unexpected exposure', name, ports=[port])

    def test_only_reviewed_services_join_the_open_networks(self):
        for name in self.config['services']:
            for network in ('edge', 'egress', 'mail', 'storage'):
                if (name, network) in (('web', 'edge'), ('web', 'storage'), ('auth', 'egress'), ('auth', 'mail'),
                                       ('notification', 'mail'), ('mailpit', 'mail'),
                                       ('board', 'storage'), ('minio', 'storage')):
                    continue
                networks = {**self.config['services'][name]['networks'], network: None}
                self.service('network', name, networks=networks)
        self.service('network', 'web', networks={**self.config['services']['web']['networks'], 'data': None})
        for name in ('apps', 'data'):
            self.service('network', 'mailpit', networks={'mail': None, name: None})
            self.service('network', 'minio', networks={'storage': None, name: None})

    def test_open_networks_are_exactly_the_reviewed_ones(self):
        for name in ('apps', 'data'):
            self.reject('must be internal', lambda config: config['networks'][name].update(internal=False))
        self.reject('must be internal', lambda config: config['networks'].update(other={'name': 'x', 'ipam': {}}))
        self.reject('Unreviewed network', lambda config: config['networks']['egress'].update(external=True))
        for name in ('edge', 'mail', 'storage'):
            self.reject('Unreviewed network', lambda config: config['networks'][name].update(driver_opts={}))

    def test_web_container_stays_hardened(self):
        self.service('hardening', 'web', cap_drop=[])
        self.service('hardening', 'web', security_opt=[])
        self.service('container policy', 'web', cap_add=['NET_BIND_SERVICE'])
        self.service('container policy', 'web', privileged=True)
        self.service('read-only', 'web', read_only=False)
        self.service('user', 'web', user='root')
        self.service('memory cap', 'web', mem_limit=str(1024 ** 3))
        self.service('Unsafe mount', 'web', volumes=[
            {'type': 'bind', 'source': '/etc', 'target': '/etc/nginx/templates', 'read_only': True}])

    def test_inbox_container_stays_hardened(self):
        self.service('hardening', 'mailpit', cap_drop=[])
        self.service('read-only', 'mailpit', read_only=False)
        self.service('user', 'mailpit', user='root')
        self.service('memory cap', 'mailpit', mem_limit=str(1024 ** 3))
        self.service('mailpit command', 'mailpit', command=['--smtp-relay-all'])
        self.service('Unreviewed setting', 'mailpit', environment={'MP_SMTP_RELAY_HOST': 'smtp.example.com'})

    def mail(self, **values):
        def change(config):
            config['services']['auth']['environment'].update(values)
        return change

    def test_mail_leaves_the_machine_encrypted_only(self):
        self.reject('Plain SMTP', self.mail(MAIL_HOST='smtp.example.com', MAIL_PORT='587'))
        self.reject('Unreviewed setting: auth MAIL_HOST', self.mail(MAIL_HOST='user:secret@smtp.example.com'))
        self.reject('Unreviewed setting: auth MAIL_PORT', self.mail(MAIL_PORT='1025 --x'))
        self.reject('Unreviewed setting: auth MAIL_STARTTLS', self.mail(MAIL_STARTTLS='maybe'))
        for changes in ({'MAIL_HOST': 'smtp.example.com', 'MAIL_PORT': '587', 'MAIL_STARTTLS': 'true'}, {'MAIL_HOST': ''}):
            run = verify(self.changed(self.mail(**changes)), '--web')
            self.assertEqual(run.returncode, 0, run.stderr)

    def test_alert_emails_reach_the_local_inbox_only(self):
        environment = self.config['services']['notification']['environment']
        for change in ({'MAIL_HOST': 'smtp.example.com'}, {'MAIL_HOST': 'smtp.example.com', 'MAIL_STARTTLS': 'true'},
                       {'MAIL_PORT': '587'}, {'MAIL_STARTTLS': 'true'}, {'MAIL_PASSWORD_FILE': '/run/secrets/x'},
                       {'MAIL_USERNAME': 'x'}, {'FRONTEND_BASE_URL': 'http://devflow.localhost:8443'}):
            self.service('Unreviewed setting: notification', 'notification', environment={**environment, **change})
        run = verify(self.changed(lambda config: config['services']['notification']['environment'].update(MAIL_HOST='')),
                     '--web')
        self.assertEqual(run.returncode, 0, run.stderr)
        for name in ('board', 'gitci', 'ai', 'gateway'):
            environment = self.config['services'][name]['environment']
            for change in ({'MAIL_HOST': 'mailpit'}, {'FRONTEND_BASE_URL': 'https://devflow.localhost:8443'}):
                self.service(f'Unreviewed setting: {name}', name, environment={**environment, **change})

    def chat(self, opened=True, key='/run/secrets/chat_webhook_key', project='split-policy', hosts=None):
        def change(config):
            config['name'] = project
            for volume, definition in config['volumes'].items():
                definition['name'] = f'{project}_{volume}'
            config['services']['notification']['environment']['CHAT_WEBHOOK_KEY_FILE'] = key
            if opened:
                config['networks']['chat-egress'].pop('internal')
            if hosts:
                config['services']['notification']['extra_hosts'] = hosts
        return change

    def test_chat_webhooks_are_off_by_default_and_apart_from_mail(self):
        self.assertIs(self.config['networks']['chat-egress'].get('internal'), True)
        self.assertEqual([name for name, s in self.config['services'].items() if 'chat-egress' in s['networks']],
                         ['notification'])
        self.assertEqual(self.config['services']['notification']['environment']['CHAT_WEBHOOK_KEY_FILE'], '')
        self.assertEqual(set(self.config['services']['notification']['networks']), {'apps', 'data', 'mail', 'chat-egress'})

    def test_operator_opens_chat_webhooks_with_the_key_and_the_network(self):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '-f', 'compose.split.web.yml', '--profile', 'provision',
             'config', '--format', 'json'], cwd=ROOT, text=True, capture_output=True, check=True,
            env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy',
                 'DEVFLOW_CHAT_WEBHOOKS_OFFLINE': 'false',
                 'DEVFLOW_CHAT_WEBHOOK_KEY_FILE': '/run/secrets/chat_webhook_key'})
        opened = json.loads(rendered.stdout)
        self.assertFalse(opened['networks']['chat-egress'].get('internal'))
        self.assertEqual(verify(opened, '--web').returncode, 0, verify(opened, '--web').stderr)
        self.assertNotEqual(verify(opened).returncode, 0)
        self.reject('Chat webhooks need', self.chat(key=''))
        self.reject('Chat webhooks need', self.chat(opened=False))

    def test_nobody_else_gets_the_chat_key_or_its_way_out(self):
        key = {'source': 'chat_webhook_key', 'target': '/run/secrets/chat_webhook_key'}
        for name in ('auth', 'gateway', 'board', 'ai', 'gitci'):
            with self.subTest(service=name):
                self.reject(f'Unreviewed network for {name}',
                            lambda c: c['services'][name]['networks'].update({'chat-egress': None}))
                self.reject(f'Unexpected secrets for {name}',
                            lambda c: c['services'][name].setdefault('secrets', []).append(key))
                self.reject(f'Unreviewed setting: {name} CHAT_WEBHOOK_KEY_FILE', lambda c: c['services'][name][
                    'environment'].update(CHAT_WEBHOOK_KEY_FILE='/run/secrets/chat_webhook_key'))
        for network in ('egress', 'ai-egress', 'edge'):
            self.reject('Unreviewed network for notification',
                        lambda c: c['services']['notification']['networks'].update({network: None}))
        for value in ('c3ludGhldGljLWNyZWRlbnRpYWw=', '/run/secrets/db_password', '/tmp/key'):
            run = verify(self.changed(self.chat(key=value)), '--web')
            self.assertIn('Unreviewed setting: notification CHAT_WEBHOOK_KEY_FILE', run.stderr)
            self.assertNotIn(value, run.stderr)
        for name in ('NOTIFICATION_WEBHOOK_KEY', 'DEVFLOW_NOTIFICATION_WEBHOOKS_ALLOWEDHOSTS_SLACK'):
            self.reject(f'Unreviewed setting: notification {name}',
                        lambda c: c['services']['notification']['environment'].update({name: 'synthetic'}))
        for change in ({'driver_opts': {'com.docker.network.bridge.enable_ip_masquerade': 'true'}}, {'external': True}):
            self.reject('Unreviewed network: chat-egress', lambda c: c['networks']['chat-egress'].update(change))

    def test_only_the_smoke_project_has_the_key_without_a_way_out(self):
        hosts, smoke = ['hooks.slack.com=2600::1', 'discord.com=10.0.0.1'], 'split-gate-a-0123abcd'
        run = verify(self.changed(self.chat(opened=False, project=smoke, hosts=hosts)), '--web')
        self.assertEqual(run.returncode, 0, run.stderr)
        for change in (self.chat(opened=True, project=smoke, hosts=hosts), self.chat(hosts=hosts),
                       self.chat(opened=False, project=smoke, hosts=['hooks.slack.com=203.0.114.1']),
                       self.chat(opened=False, project=smoke, hosts=[*hosts, 'auth=10.0.0.2'])):
            self.reject('Permissive container policy: notification', change)

        def elsewhere(config):
            self.chat(opened=False, project=smoke)(config)
            config['services']['board']['extra_hosts'] = hosts
        self.reject('Permissive container policy: board', elsewhere)

    def test_public_host_keeps_the_mail_domain_check(self):
        def hosted(config):
            origin = 'https://app.devflow.example:8443'
            config['services']['web']['environment']['DEVFLOW_EDGE_HOST'] = 'app.devflow.example'
            config['services']['web']['build']['args']['VITE_TURNSTILE_SITE_KEY'] = '0x4AAAAAAAreviewedkey000'
            config['services']['gateway']['environment']['DEVFLOW_ALLOWED_ORIGINS'] = origin
            for name in ('auth', 'notification'):
                config['services'][name]['environment']['FRONTEND_BASE_URL'] = origin
            config['services']['minio']['environment']['MINIO_API_CORS_ALLOW_ORIGIN'] = origin
        self.reject('mail domain check', hosted)

        def checked(config):
            hosted(config)
            config['services']['auth']['environment']['REGISTRATION_MX_CHECK_ENABLED'] = 'true'
        # HostedPolicyTests has the configuration that a public host accepts.
        self.reject('demo inbox is only for localhost', checked)

    def test_gateway_believes_only_the_web_address(self):
        environment = self.config['services']['gateway']['environment']
        for value in ('', r'10\.213\.85\.11'):
            self.service('trusted proxy', 'gateway', environment={**environment, 'DEVFLOW_SPLIT_TRUSTED_PROXIES': value})

    def test_one_public_origin_everywhere(self):
        for name, key in (('gateway', 'DEVFLOW_ALLOWED_ORIGINS'), ('auth', 'FRONTEND_BASE_URL'),
                          ('notification', 'FRONTEND_BASE_URL')):
            environment = self.config['services'][name]['environment']
            self.service('public origin', name, environment={**environment, key: 'https://other.example'})
        environment = self.config['services']['gateway']['environment']
        for value in ('*', 'http://devflow.localhost', 'https://a.example,https://b.example'):
            self.service('Unreviewed setting', 'gateway', environment={**environment, 'DEVFLOW_ALLOWED_ORIGINS': value})

    def test_published_turnstile_test_key_never_leaves_localhost(self):
        def hosted(config):
            config['services']['web']['environment']['DEVFLOW_EDGE_HOST'] = 'app.devflow.example'
            config['services']['gateway']['environment']['DEVFLOW_ALLOWED_ORIGINS'] = 'https://app.devflow.example:8443'
            for name in ('auth', 'notification'):
                config['services'][name]['environment']['FRONTEND_BASE_URL'] = 'https://app.devflow.example:8443'
        self.reject('Turnstile test key', hosted)

    def test_bot_check_stays_on_while_auth_reaches_the_internet(self):
        def smoke(config):
            config['name'] = 'split-gate-a-0123abcd'
            config['services']['auth']['environment']['TURNSTILE_ENABLED'] = 'false'
            for name, volume in config['volumes'].items():
                volume['name'] = f"{config['name']}_{name}"
        self.reject('Unreviewed setting: auth TURNSTILE_ENABLED', smoke)

        def isolated(config):
            smoke(config)
            del config['services']['auth']['networks']['egress']
        run = verify(self.changed(isolated), '--web')
        self.assertEqual(run.returncode, 0, run.stderr)


    def test_storage_is_published_through_web_only_and_only_on_loopback(self):
        page = {'mode': 'ingress', 'target': 443, 'published': '8443', 'protocol': 'tcp', 'host_ip': '127.0.0.1'}
        port = {**page, 'target': 9000, 'published': '9000'}
        self.assertNotIn('ports', self.config['services']['minio'])
        self.service('Unexpected exposure', 'minio', ports=[port])
        for change in ({'host_ip': '0.0.0.0'}, {'target': 9001}, {'protocol': 'udp'}):
            self.service('Unexpected exposure', 'web', ports=[page, {**port, **change}])
        self.service('Unexpected exposure', 'web', ports=[page])
        self.service('Unexpected exposure', 'web', ports=[page, port, {**port, 'target': 9001, 'published': '9001'}])

    def test_storage_container_stays_hardened(self):
        self.service('hardening', 'minio', cap_drop=[])
        self.service('hardening', 'minio', security_opt=[])
        self.service('container policy', 'minio', privileged=True)
        self.service('read-only', 'minio', read_only=False)
        self.service('user', 'minio', user='root')
        self.service('memory cap', 'minio', mem_limit=None)
        self.service('memory cap', 'minio', mem_limit=str(4 * 1024 ** 3))
        self.service('minio command', 'minio', command=['server', '/data', '--console-address', ':9001'])
        self.service('minio entrypoint', 'minio', entrypoint=['sh'])
        self.service('minio healthcheck', 'minio', healthcheck={'test': ['CMD', 'true']})
        self.service('Unsafe mount', 'minio', volumes=[{'type': 'bind', 'source': '/srv', 'target': '/data'}])

    def test_storage_keys_reach_board_and_storage_as_files_only(self):
        for name, key in (('minio', 'MINIO_ROOT_PASSWORD'), ('board', 'STORAGE_SECRET_KEY'),
                          ('board', 'DEVFLOW_STORAGE_SECRET_KEY')):
            environment = self.config['services'][name]['environment']
            self.service('Unreviewed setting', name, environment={**environment, key: 'a-plain-value'})
        for name, key in (('minio', 'MINIO_ROOT_PASSWORD_FILE'), ('board', 'SPRING_CONFIG_IMPORT')):
            environment = self.config['services'][name]['environment']
            self.service('Unreviewed setting', name, environment={**environment, key: '/tmp/other'})
        secrets = self.config['services']['minio']['secrets']
        self.service('Unexpected secrets', 'gateway', secrets=[*self.config['services']['gateway']['secrets'],
                                                             secrets[0]])
        self.service('Unexpected secrets', 'minio', secrets=secrets[:1])

    def storage_origin(self, origin):
        def change(config):
            config['services']['board']['environment']['STORAGE_PUBLIC_ENDPOINT'] = origin
            config['services']['web']['environment']['DEVFLOW_STORAGE_ORIGIN'] = origin
        return change

    def test_the_browser_and_board_agree_on_one_separate_storage_origin(self):
        for name, key in (('board', 'STORAGE_PUBLIC_ENDPOINT'), ('web', 'DEVFLOW_STORAGE_ORIGIN')):
            environment = self.config['services'][name]['environment']
            self.service('storage origin', name, environment={**environment, key: 'http://files.localhost:9000'})
        # The application's own name and its subdomains are forced to HTTPS by the edge's HSTS header.
        for origin in ('http://devflow.localhost:9000',
                       'http://files.devflow.localhost:9000', 'http://storage.localhost:9001'):
            with self.subTest(origin=origin):
                self.reject('storage origin', self.storage_origin(origin))
        # Plain HTTP stays on this machine.
        for origin in ('http://files.example.com:9000', 'http://10.0.0.5:9000', 'https://devflow.localhost:8443', '*'):
            with self.subTest(origin=origin):
                self.reject('Unreviewed setting', self.storage_origin(origin))
        environment = self.config['services']['minio']['environment']
        for value in ('*', 'https://other.example', 'https://devflow.localhost:8443,https://other.example'):
            self.service('', 'minio', environment={**environment, 'MINIO_API_CORS_ALLOW_ORIGIN': value})
        self.service('Unreviewed setting', 'minio', environment={**environment, 'MINIO_BROWSER': 'on'})

    def test_storage_belongs_to_the_web_overlay(self):
        self.assertIn('minio', self.config['services'])
        run = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', 'config', '--format', 'json'], cwd=ROOT,
            env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy'},
            text=True, capture_output=True, check=True)
        base = json.loads(run.stdout)
        self.assertNotIn('minio', base['services'])
        self.assertNotIn('storage', base['networks'])
        self.assertFalse([key for key in base['services']['board']['environment'] if 'STORAGE' in key])


class StorageSecretTests(unittest.TestCase):
    NAMES = ('storage_access_key', 'storage_secret_key')

    def shell(self, script, directory):
        subprocess.run(['bash', '-euo', 'pipefail', '-c', 'source scripts/split/auth_secrets.sh\n' + script, 'bash',
                        directory], cwd=ROOT, check=True, capture_output=True, text=True)

    def test_a_new_stack_gets_its_own_random_pair(self):
        with tempfile.TemporaryDirectory() as first, tempfile.TemporaryDirectory() as second:
            for directory in (first, second):
                self.shell('new_stack_secrets "$1"', directory)
            for name in self.NAMES:
                value = Path(first, name).read_text().strip()
                self.assertGreaterEqual(len(value), 16)
                self.assertNotEqual(value, Path(second, name).read_text().strip())

    def test_an_older_demo_state_gets_only_what_is_missing(self):
        create = ('eval "$(sed -n \'/^create_credentials() {/,/^}/p\' scripts/split/demo.sh)"\n'
                  'SPLIT_SECRETS=$1; create_credentials')
        with tempfile.TemporaryDirectory() as directory:
            Path(directory, 'admin').write_text('kept\n')
            Path(directory, 'board_runtime').write_text('kept too\n')
            self.shell(create, directory)
            self.assertEqual(sorted(os.listdir(directory)), sorted(['admin', 'board_runtime', *self.NAMES]))
            self.assertEqual(Path(directory, 'admin').read_text(), 'kept\n')
            self.assertEqual(Path(directory, 'board_runtime').read_text(), 'kept too\n')
            values = {name: Path(directory, name).read_text() for name in self.NAMES}
            for name in self.NAMES:
                self.assertEqual(Path(directory, name).stat().st_mode & 0o777, 0o444)
            # A second run changes nothing, also when only one of the pair survived.
            self.shell(create, directory)
            self.assertEqual({name: Path(directory, name).read_text() for name in self.NAMES}, values)
            Path(directory, 'storage_secret_key').unlink()
            self.shell(create, directory)
            self.assertEqual(Path(directory, 'storage_access_key').read_text(), values['storage_access_key'])
            self.assertTrue(Path(directory, 'storage_secret_key').read_text().strip())


class StorageImageTests(unittest.TestCase):
    def test_runs_the_same_checked_binary_as_local_compose(self):
        pinned = (ROOT / 'backend/app/src/test/resources/minio/Dockerfile').read_text()
        split = (ROOT / 'deploy/split/minio/Dockerfile').read_text()
        [release] = re.findall(r'server=(RELEASE\.[0-9TZ-]+)', split)
        self.assertIn(release, pinned)
        checksums = re.findall(r'server_sha=([0-9a-f]+)', split)
        self.assertEqual(checksums, re.findall(r'server_sha=([0-9a-f]+)', pinned))
        self.assertRegex(split, r'FROM alpine:[0-9.]+@sha256:[0-9a-f]{64}\n')


class GitHubLogsPolicyTests(unittest.TestCase):
    """GitCI gets a way out only together with the log download and its token file."""
    SETTING = 'SPLIT_GITCI_GITHUB_LOG_TOKENS_FILE'
    TOKENS = '/run/secrets/gitci_github_logs'

    @classmethod
    def setUpClass(cls):
        files = ('compose.split.yml', 'compose.split.web.yml', 'compose.split.github-logs.yml')
        rendered = subprocess.run(
            ['docker', 'compose', *(part for file in files for part in ('-f', file)), '--profile', 'provision',
             'config', '--format', 'json'],
            cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy'},
            text=True, capture_output=True, check=True)
        cls.config = json.loads(rendered.stdout)

    def reject(self, expected, change, *args):
        config = copy.deepcopy(self.config)
        change(config['services'], config)
        run = verify(config, *(args or ('--web',)))
        self.assertNotEqual(run.returncode, 0, expected)
        self.assertIn(expected, run.stderr)

    def test_overlay_passes_only_on_top_of_the_web_stack(self):
        run = verify(self.config, '--web')
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertNotEqual(verify(self.config).returncode, 0)
        self.assertEqual(set(self.config['services']['gitci']['networks']), {'apps', 'data', 'egress'})
        self.assertNotIn('ports', self.config['services']['gitci'])

    def test_each_part_needs_the_others(self):
        self.reject('Unreviewed network for gitci', lambda services, _: services['gitci']['environment'].pop(self.SETTING))
        self.reject('Unexpected secrets for gitci', lambda services, _: services['gitci']['secrets'].pop())
        self.reject('GitHub logs need', lambda services, _: services['gitci']['networks'].pop('egress'))

        def no_download(services, _):
            services['gitci']['environment'].pop(self.SETTING)
            services['gitci']['networks'].pop('egress')
        self.reject('Unexpected secrets for gitci', no_download)

    def test_token_comes_from_its_own_file_only(self):
        token = 'github_pat_' + 'canary0' * 6
        for value in (token, '', '/run/secrets/gitci_key', '/tmp/tokens'):
            self.reject(f'Unreviewed setting: gitci {self.SETTING}',
                        lambda services, _: services['gitci']['environment'].update({self.SETTING: value}))
        for key in ('GITHUB_TOKEN', 'SPLIT_GITCI_GITHUB_LOG_TOKENS'):
            config = copy.deepcopy(self.config)
            config['services']['gitci']['environment'][key] = token
            run = verify(config, '--web')
            self.assertIn(f'Unreviewed setting: gitci {key}', run.stderr)
            self.assertNotIn(token, run.stderr)
        self.reject('Unreviewed secret source', lambda _, config: config['secrets']['gitci_github_logs'].update(
            file='/etc/passwd'))

    def test_nobody_else_gets_the_token_or_the_way_out(self):
        for name in ('gateway', 'board', 'ai', 'notification', 'postgres', 'web'):
            with self.subTest(service=name):
                self.reject('network', lambda services, _: services[name]['networks'].update(egress=None))
        self.reject('Unexpected secrets for board', lambda services, _: services['board']['secrets'].append(
            {'source': 'gitci_github_logs', 'target': self.TOKENS}))
        self.reject('Unreviewed setting: board', lambda services, _: services['board']['environment'].update(
            {self.SETTING: self.TOKENS}))


def rendered_with(*overlays, **env):
    files = ('compose.split.yml', 'compose.split.web.yml', *overlays)
    run = subprocess.run(
        ['docker', 'compose', *(part for file in files for part in ('-f', file)), '--profile', 'provision',
         'config', '--format', 'json'], cwd=ROOT, text=True, capture_output=True, check=True,
        env={**os.environ, 'SPLIT_SECRETS': SECRETS, 'COMPOSE_PROJECT_NAME': 'split-policy', **env})
    return json.loads(run.stdout)


class OverlayPolicyTests(unittest.TestCase):
    """What the operator settings of the AI provider, the SMTP server and the GitHub App may change."""
    SMTP = {'DEVFLOW_MAIL_HOST': 'smtp.example.com', 'DEVFLOW_MAIL_USERNAME': 'user123@smtp.example.com',
            'DEVFLOW_MAIL_FROM': 'DevFlow <no-reply@example.com>'}

    @classmethod
    def setUpClass(cls):
        cls.smtp = rendered_with('compose.split.smtp.yml', **cls.SMTP)
        cls.app = rendered_with('compose.split.github-app.yml')

    def accept(self, config):
        run = verify(config, '--web')
        self.assertEqual(run.returncode, 0, run.stderr)

    def reject(self, base, expected, change):
        config = copy.deepcopy(base)
        change(config['services'], config)
        run = verify(config, '--web')
        self.assertNotEqual(run.returncode, 0, expected)
        self.assertIn(expected, run.stderr)
        return run

    def test_ai_settings_reach_ai_under_the_names_of_the_monolith(self):
        values = {'OPENAI_BASE_URL': 'http://172.17.0.1:20128', 'OPENAI_MODEL': 'cx/model-1', 'GEMINI_MODEL': 'gemini-x',
                  'AI_CHAT_MODEL': 'a', 'AI_QA_MODEL': 'b', 'AI_BREAKDOWN_MODEL': 'c', 'AI_CI_SUMMARY_MODEL': 'd',
                  'DEVFLOW_AI_SUGGESTEDFIX_MODEL': 'e', 'DEVFLOW_AI_AICHECKLIST_MODEL': 'f',
                  'DEVFLOW_AI_TASKSUMMARY_MODEL': 'g', 'DEVFLOW_AI_BOARDDRAFT_MODEL': 'h',
                  'AI_STRUCTURED_OUTPUT_ENABLED': 'false', 'AI_REQUIRE_PROVIDER': 'true'}
        config = rendered_with(**values)
        self.assertEqual(values, {key: config['services']['ai']['environment'][key] for key in values})
        self.accept(config)
        properties = (ROOT / 'backend/service-ai/src/main/resources/application.properties').read_text()
        for name in values:
            if not name.startswith('DEVFLOW_AI_'):  # Spring reads those without a placeholder.
                self.assertIn('=${' + name + ':', properties)
        for name in ('auth', 'gateway', 'board'):
            for key in ('OPENAI_BASE_URL', 'AI_QA_MODEL', 'AI_STRUCTURED_OUTPUT_ENABLED', 'AI_REQUIRE_PROVIDER'):
                self.reject(config, f'Unreviewed setting: {name} {key}',
                            lambda services, _: services[name]['environment'].update({key: values[key]}))

    def test_the_provider_key_travels_encrypted_or_stays_on_a_private_network(self):
        config = rendered_with()

        def url(value):
            changed = copy.deepcopy(config)
            changed['services']['ai']['environment']['OPENAI_BASE_URL'] = value
            return changed
        for value in ('https://api.openai.com', 'https://openrouter.ai/api', 'https://ai.example.com:8443',
                      'http://10.1.2.3:8000', 'http://192.168.1.5:11434'):
            with self.subTest(accepted=value):
                self.accept(url(value))
        for value in ('http://api.example.com', 'http://8.8.8.8:80', 'http://169.254.169.254:80', 'http://172.32.0.1:80',
                      'http://999.1.1.1:80', 'http://10.1.2.3:99999', 'https://user:synthetic@ai.example.com',
                      'https://ai.example.com/v1?key=synthetic', 'https://ai.example.com/v1', 'https://ai.example.com/api/v1/', 'file:///etc/passwd', ''):
            with self.subTest(refused=value):
                run = verify(url(value), '--web')
                self.assertIn('Unreviewed setting: ai OPENAI_BASE_URL', run.stderr)

    def test_long_model_names_are_accepted(self):
        config = rendered_with()
        for value in ('gemini-2.5-flash-lite-preview-09-2025', 'meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8'):
            with self.subTest(value):
                config['services']['ai']['environment']['OPENAI_MODEL'] = value
                self.accept(config)

    def test_a_uuid_key_pasted_as_a_model_is_refused(self):
        self.reject(rendered_with(), 'Unreviewed setting: ai OPENAI_MODEL', lambda services, _: services['ai'][
            'environment'].update(OPENAI_MODEL='00000000-0000-4000-8000-000000000000'))

    def test_a_key_pasted_as_a_model_is_refused_and_not_repeated(self):
        config = rendered_with()
        key = 'sk-' + 'canary0' * 7
        for name in ('OPENAI_MODEL', 'DEVFLOW_AI_BOARDDRAFT_MODEL'):
            run = self.reject(config, f'Unreviewed setting: ai {name}',
                              lambda services, _: services['ai']['environment'].update({name: key}))
            self.assertNotIn(key, run.stderr)

    def test_smtp_overlay_serves_auth_and_notification_only_on_the_web_stack(self):
        self.accept(self.smtp)
        self.assertNotEqual(verify(self.smtp).returncode, 0)
        auth, notification = (self.smtp['services'][name] for name in ('auth', 'notification'))
        for service in (auth, notification):
            self.assertEqual({'MAIL_HOST': 'smtp.example.com', 'MAIL_PORT': '587', 'MAIL_STARTTLS': 'true',
                              'MAIL_USERNAME': 'user123@smtp.example.com',
                              'MAIL_PASSWORD_FILE': '/run/secrets/smtp_password',
                              'MAIL_FROM': 'DevFlow <no-reply@example.com>'},
                             {key: value for key, value in service['environment'].items() if key.startswith('MAIL_')})
        self.assertEqual(auth['environment']['REGISTRATION_MX_CHECK_ENABLED'], 'true')
        self.assertIn('egress', notification['networks'])

    def test_smtp_parts_need_each_other(self):
        def without(key, *names):
            return lambda services, _: [services[name]['environment'].pop(key) for name in names]
        for names in (('auth',), ('notification',), ('auth', 'notification')):
            self.reject(self.smtp, 'Unreviewed network for notification', without('MAIL_PASSWORD_FILE', *names))
        self.reject(self.smtp, 'SMTP needs', lambda services, _: services['notification']['networks'].pop('egress'))
        for name in ('auth', 'notification'):
            self.reject(self.smtp, f'Unexpected secrets for {name}', lambda services, _: services[name]['secrets'].pop())
        self.reject(self.smtp, 'one SMTP server',
                    lambda services, _: services['notification']['environment'].update(MAIL_HOST='smtp.example.org'))

    def test_smtp_stays_encrypted_and_its_password_stays_in_the_file(self):
        secret = 'xsmtpsib-' + 'canary0' * 8
        for key, value in (('MAIL_STARTTLS', 'false'), ('MAIL_HOST', 'mailpit'), ('MAIL_HOST', 'u:p@smtp.example.com'),
                           ('MAIL_USERNAME', secret), ('MAIL_USERNAME', ''), ('MAIL_PASSWORD_FILE', secret),
                           ('MAIL_PASSWORD_FILE', '/tmp/x'), ('MAIL_FROM', 'nobody'), ('MAIL_FROM', 'A <a@b.example>\nBcc: x'),
                           ('MAIL_PASSWORD', secret)):
            for name in ('auth', 'notification'):
                with self.subTest(service=name, key=key):
                    run = self.reject(self.smtp, f'Unreviewed setting: {name} {key}',
                                      lambda services, _: services[name]['environment'].update({key: value}))
                    self.assertNotIn(secret, run.stderr)
        for name in ('board', 'gitci', 'ai', 'gateway'):
            self.reject(self.smtp, f'Unreviewed setting: {name} MAIL_PASSWORD_FILE', lambda services, _: services[name][
                'environment'].update(MAIL_PASSWORD_FILE='/run/secrets/smtp_password'))

    def test_github_app_passes_alone_and_with_the_logs(self):
        self.accept(self.app)
        self.assertNotEqual(verify(self.app).returncode, 0)
        self.accept(rendered_with('compose.split.github-logs.yml', 'compose.split.github-app.yml',
                                  'compose.split.smtp.yml', **self.SMTP))

    def test_github_app_parts_need_each_other(self):
        key = 'DEVFLOW_GITCI_PULLREQUESTAPP_PRIVATEKEYFILE'
        self.reject(self.app, 'Unreviewed network for gitci', lambda services, _: services['gitci']['environment'].pop(key))
        self.reject(self.app, 'The GitHub App needs', lambda services, _: services['gitci']['networks'].pop('egress'))
        self.reject(self.app, 'Unexpected secrets for gitci', lambda services, _: services['gitci']['secrets'].pop())
        for setting, value in ((key, '/tmp/key'), ('SPRING_CONFIG_IMPORT', 'file:/tmp/x.properties'),
                               ('DEVFLOW_GITCI_PULLREQUESTAPP_APPID', '123')):
            self.reject(self.app, f'Unreviewed setting: gitci {setting}',
                        lambda services, _: services['gitci']['environment'].update({setting: value}))
        self.reject(self.app, 'Unreviewed secret source', lambda _, config: config['secrets'][
            'gitci_github_app_key'].update(file='/tmp/key'))

    def test_demo_adds_each_overlay_only_on_request(self):
        with tempfile.TemporaryDirectory() as directory:
            log, docker = Path(directory, 'docker.log'), Path(directory, 'docker')
            docker.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >> "$DOCKER_LOG"\n')
            docker.chmod(0o755)
            env = {key: value for key, value in os.environ.items() if key not in ('DEVFLOW_SMTP', 'DEVFLOW_GITHUB_APP')}
            env.update(PATH=f'{directory}:{os.environ["PATH"]}', DOCKER_LOG=str(log), DEVFLOW_DEMO_STATE=directory)

            def calls(**extra):
                log.write_text('')
                subprocess.run(['bash', 'scripts/split/demo.sh', 'status'], cwd=ROOT, env={**env, **extra},
                               check=True, capture_output=True)
                return log.read_text()
            for flag, overlay in (('DEVFLOW_SMTP', 'smtp'), ('DEVFLOW_GITHUB_APP', 'github-app')):
                self.assertNotIn(f'compose.split.{overlay}.yml', calls())
                self.assertIn(f'-f compose.split.{overlay}.yml', calls(**{flag: 'true'}))

    def test_the_memory_switch_of_the_demo_turns_all_flags_on_and_keeps_an_explicit_no(self):
        fix, answers = 'DEVFLOW_GITCI_RESOLUTIONS_ENABLED', 'DEVFLOW_AI_OUTCOMES_ENABLED'
        analysis = 'DEVFLOW_AI_AUTO_ANALYSIS_ENABLED'
        with tempfile.TemporaryDirectory() as directory:
            docker = Path(directory, 'docker')
            docker.write_text(f'#!/bin/sh\necho "flags ${{{fix}-unset}} ${{{answers}-unset}} ${{{analysis}-unset}}"\n')
            docker.chmod(0o755)
            env = {key: value for key, value in os.environ.items() if key not in ('DEVFLOW_CI_MEMORY', fix, answers, analysis)}
            env.update(PATH=f'{directory}:{os.environ["PATH"]}', DEVFLOW_DEMO_STATE=directory)
            for extra, flags in (({}, 'unset unset unset'),
                                 ({'DEVFLOW_CI_MEMORY': 'false'}, 'unset unset unset'),
                                 ({'DEVFLOW_CI_MEMORY': 'true'}, 'true true true'),
                                 ({'DEVFLOW_CI_MEMORY': 'true', answers: 'false'}, 'true false true'),
                                 ({'DEVFLOW_CI_MEMORY': 'true', analysis: 'false'}, 'true true false'),
                                 ({'DEVFLOW_CI_MEMORY': 'true', fix: 'false'}, 'false true true')):
                with self.subTest(extra=extra):
                    output = subprocess.run(['bash', 'scripts/split/demo.sh', 'status'], cwd=ROOT, env={**env, **extra},
                                            check=True, capture_output=True, text=True).stdout
                    self.assertIn(f'flags {flags}\n', output)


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
