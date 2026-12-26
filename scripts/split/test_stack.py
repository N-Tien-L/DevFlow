import json
from pathlib import Path
import subprocess
import sys
import unittest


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
