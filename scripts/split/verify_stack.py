"""Reject unsafe rendered configuration before starting any container."""
import json
import sys

owners = {'auth': 4, 'board': 6, 'gitci': 4, 'ai': 3, 'notification': 3}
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
        expected = [] if name == 'gateway' else [
            name.replace('migrate-', '') + ('_migration' if name.startswith('migrate-') else '_runtime')]
        if secrets != expected:
            raise ValueError(f'Unexpected secrets for {name}')
        if name in owners and service['depends_on']['migrate-' + name]['condition'] != 'service_completed_successfully':
            raise ValueError('Missing migration barrier')
if services.get('provision', {}).get('profiles') != ['provision']:
    raise ValueError('Provision requires the provision profile exclusively')
if not set(owners).union({'gateway', 'postgres', 'rabbitmq', 'redis'}).issubset(services):
    raise ValueError('Missing split service')
