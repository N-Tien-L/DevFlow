"""Reject unsafe rendered configuration before starting any container."""
import json
import re
import sys

owners = {'auth': 4, 'board': 6, 'gitci': 4, 'ai': 3, 'notification': 3}
# Reviewed budget in MiB, design section 8. A new service needs its own entry.
memory_caps = {'postgres': 1280, 'rabbitmq': 512, 'redis': 192, 'gateway': 448, 'auth': 512, 'board': 640,
               'gitci': 512, 'ai': 640, 'notification': 448, 'provision': 128,
               **{'migrate-' + owner: 320 for owner in owners}}
extra_capabilities = {'postgres': {'CHOWN', 'DAC_OVERRIDE', 'FOWNER', 'SETGID', 'SETUID'}}
persistent = {'postgres', 'rabbitmq'}
host_paths = ('/', '/etc', '/home', '/proc', '/root', '/run', '/sys', '/var', '/var/run')
secret_name = re.compile(r'(?i)(password|passwd|secret|token|credential|private_key|api_key|access_key)|_key$')
secret_argument = re.compile(r'(?i)(password|passwd|requirepass|secret|token|api[-_]?key)[= ]+[^\s/]')


def check_policy(name, service):
    if (service.get('mem_limit') != str(memory_caps.get(name, 0) * 1024 ** 2)
            or service.get('memswap_limit') not in (None, service['mem_limit'])):
        raise ValueError(f'Unreviewed memory cap: {name}')
    if (any(service.get(key) for key in ('privileged', 'pid', 'ipc', 'uts', 'userns_mode', 'cgroup', 'devices',
                                         'device_cgroup_rules', 'gpus', 'extra_hosts'))
            or set(service['security_opt']) != {'no-new-privileges:true'}
            or not set(service.get('cap_add') or []) <= extra_capabilities.get(name, set())):
        raise ValueError(f'Permissive container policy: {name}')
    if (name in owners or name == 'gateway' or name.startswith('migrate-')) and service.get('read_only') is not True:
        raise ValueError(f'Root filesystem must be read-only: {name}')
    for mount in service.get('volumes') or []:
        source = mount.get('source', '')
        if mount['type'] == 'bind':
            allowed = mount.get('read_only') and source not in host_paths and not source.endswith('.sock')
        else:
            allowed = mount['type'] == 'tmpfs' or (mount['type'] == 'volume' and name in persistent)
        if not allowed:
            raise ValueError(f'Unsafe mount: {name}')
    values = {**(service.get('environment') or {}), **(service.get('build', {}).get('args') or {})}
    for key, value in values.items():
        if secret_name.search(key.removesuffix('_FILE')) and not (
                key.endswith('_FILE') and str(value).startswith('/run/secrets/')):
            raise ValueError(f'Literal secret in configuration: {name} {key}')
    for key in ('command', 'entrypoint'):
        words = service.get(key) or []
        if secret_argument.search(words if isinstance(words, str) else ' '.join(words)):
            raise ValueError(f'Literal secret in configuration: {name} {key}')


config = json.load(sys.stdin)
services = config['services']
for network in config['networks'].values():
    if not network.get('internal'):
        raise ValueError('All split networks must be internal')
for name, service in services.items():
    if service.get('ports') or service.get('network_mode') or not service.get('mem_limit'):
        raise ValueError(f'Unexpected exposure or missing memory cap: {name}')
    if 'ALL' not in service.get('cap_drop', []) or 'no-new-privileges:true' not in service.get('security_opt', []):
        raise ValueError(f'Missing container hardening: {name}')
    if name == 'redis' and service['command'][2:] != [
            '--save', '', '--appendonly', 'no', '--maxmemory', '144mb', '--maxmemory-policy', 'noeviction']:
        raise ValueError('Unsafe cache persistence or eviction policy')
    if name == 'gateway' and set(service.get('networks', {})) != {'apps'}:
        raise ValueError('Gateway must only join the apps network')
    if name.startswith('migrate-') and set(service.get('depends_on', {})) != {'postgres'}:
        raise ValueError('Migration must be independent of offline provisioning')
    if name in owners or name.startswith('migrate-') or name == 'gateway':
        secrets = [s['source'] for s in service.get('secrets', [])]
        if name == 'gateway':
            expected = ['internal_hmac']
        elif name.startswith('migrate-'):
            expected = [name.replace('migrate-', '') + '_migration']
        elif name == 'auth':
            expected = ['auth_runtime', 'cache', 'internal_hmac']
        elif name == 'board':
            expected = ['board_runtime', 'broker_password', 'internal_hmac']
        elif name == 'gitci':
            expected = ['gitci_runtime', 'broker_password', 'internal_hmac', 'gitci_key']
        elif name == 'ai':
            expected = ['ai_runtime', 'broker_password', 'internal_hmac']
        elif name == 'notification':
            expected = ['notification_runtime', 'broker_password', 'internal_hmac']
        else:
            expected = [name + '_runtime']
        if secrets != expected:
            raise ValueError(f'Unexpected secrets for {name}: got {secrets}, expected {expected}')
        if name in owners and service['depends_on']['migrate-' + name]['condition'] != 'service_completed_successfully':
            raise ValueError('Missing migration barrier')
if services.get('provision', {}).get('profiles') != ['provision']:
    raise ValueError('Provision requires the provision profile exclusively')
if not set(owners).union({'gateway', 'postgres', 'rabbitmq', 'redis'}).issubset(services):
    raise ValueError('Missing split service')
for name, service in services.items():
    check_policy(name, service)
