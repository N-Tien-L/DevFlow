import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]


def verify(config):
    return subprocess.run([sys.executable, Path(__file__).with_name('verify_stack.py')],
                          input=json.dumps(config), text=True, capture_output=True)


class DeployPolicyTests(unittest.TestCase):
    """Change one setting of the real Compose file at a time."""

    @classmethod
    def setUpClass(cls):
        rendered = subprocess.run(
            ['docker', 'compose', '-f', 'compose.split.yml', '--profile', 'provision', 'config', '--format', 'json'],
            cwd=ROOT, env={**os.environ, 'SPLIT_SECRETS': '/nonexistent', 'COMPOSE_PROJECT_NAME': 'split-policy'},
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

    def test_rejects_permissive_container_policies(self):
        cases = (
            {'privileged': True}, {'pid': 'host'}, {'ipc': 'host'}, {'userns_mode': 'host'},
            {'devices': [{'source': '/dev/kvm', 'target': '/dev/kvm', 'permissions': 'rwm'}]},
            {'cap_add': ['SYS_ADMIN']}, {'cap_add': ['NET_BIND_SERVICE']},
            {'security_opt': ['no-new-privileges:true', 'seccomp:unconfined']},
        )
        for change in cases:
            with self.subTest(change=change):
                self.reject('container policy', 'gateway', **change)
        self.reject('container policy', 'postgres', cap_add=['CHOWN', 'SYS_ADMIN'])
        for service in ('gateway', 'auth', 'notification', 'migrate-ai'):
            with self.subTest(read_only=service):
                self.reject('read-only', service, read_only=False)

    def test_rejects_unsafe_mounts(self):
        for source, read_only in (('/var/run/docker.sock', True), ('/', True), ('/tmp/writable', False)):
            with self.subTest(source=source):
                self.reject('Unsafe mount', 'gitci', volumes=[
                    {'type': 'bind', 'source': source, 'target': '/mnt', 'read_only': read_only}])

    def test_rejects_literal_secrets_in_environment_or_command(self):
        for name in ('DB_PASSWORD', 'SPLIT_OPERATOR_REPLAY_TOKEN', 'OPENAI_API_KEY', 'JWT_SECRET'):
            with self.subTest(name=name):
                self.reject('Literal secret', 'ai', environment={name: 'synthetic'})
        self.reject('Literal secret', 'ai', environment={'DB_PASSWORD_FILE': 'synthetic'})
        self.reject('Literal secret', 'rabbitmq', command=['--password=synthetic'])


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
