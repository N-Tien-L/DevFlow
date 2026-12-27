"""Reject unsafe rendered configuration before starting any container."""
import json
import os
from pathlib import Path
import re
import sys

owners = {'auth': 4, 'board': 6, 'gitci': 4, 'ai': 3, 'notification': 3}
# Reviewed budget in MiB, design section 8. A new service needs its own entry.
memory_caps = {'postgres': 1280, 'rabbitmq': 512, 'redis': 192, 'gateway': 448, 'auth': 512, 'board': 640,
               'gitci': 512, 'ai': 640, 'notification': 448, 'provision': 128,
               **{'migrate-' + owner: 320 for owner in owners}}
extra_capabilities = {'postgres': {'CHOWN', 'DAC_OVERRIDE', 'FOWNER', 'SETGID', 'SETUID'}}
# Everything below lists what was reviewed. Any other setting is refused until it is added here.
service_keys = {'build', 'cap_add', 'cap_drop', 'command', 'depends_on', 'entrypoint', 'environment', 'healthcheck',
                'hostname', 'image', 'logging', 'mem_limit', 'memswap_limit', 'networks', 'profiles', 'pull_policy',
                'read_only', 'secrets', 'security_opt', 'stop_grace_period', 'tmpfs', 'user', 'volumes'}
scripts = Path(__file__).resolve().parent
secrets_directory = Path(os.path.abspath(os.environ.get('SPLIT_SECRETS') or '/nonexistent'))
volume_mounts = {'postgres': ('pgdata', '/var/lib/postgresql/data'), 'rabbitmq': ('rabbitdata', '/var/lib/rabbitmq')}
# The smoke overlays add files from the private secrets directory.
bind_mounts = {
    'provision': {(str(scripts / 'provision.sh'), '/provision.sh')},
    'gitci': {(str(secrets_directory / 'smoke-webhook'), '/run/secrets/smoke-webhook'),
              (str(secrets_directory / 'logs'), '/run/ci-logs')},
}
settings = {'REDIS_HOST', 'REDIS_PORT', 'SPLIT_BROKER_HOST', 'SPLIT_BROKER_PORT', 'SPLIT_BROKER_USER',
            'RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS', 'SPLIT_AI_DETERMINISTIC_FIXTURE'}
# Each belongs to one service and may only hold this value.
fixed_values = {('gitci', 'SPLIT_GITCI_KEY_FILE'): '/run/secrets/gitci_key',  # recovery.py binds backups to this file
                ('auth', 'DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE'): '/run/secrets/auth_jwt_private',
                ('auth', 'DEVFLOW_SPLIT_JWT_PUBLIC_KEY_FILE'): '/run/secrets/auth_jwt_public',
                ('auth', 'SPRING_CONFIG_IMPORT'): 'configtree:/run/secrets/auth-config/',
                ('auth', 'REDIS_PASSWORD_FILE'): '/run/secrets/cache',
                ('postgres', 'POSTGRES_PASSWORD_FILE'): '/run/secrets/admin',
                **{(owner, 'SPLIT_BROKER_PASSWORD_FILE'): '/run/secrets/broker_password'
                   for owner in owners if owner != 'auth'},
                **{(name, 'SPLIT_INTERNAL_SECRET_FILE'): '/run/secrets/internal_hmac' for name in (*owners, 'gateway')}}
runtime = {owner: (owner + '_runtime', 'db_password') for owner in owners}
broker_client = [('broker_password', 'broker_password'), ('internal_hmac', 'internal_hmac')]
# Every secret that a service may read, and the file below /run/secrets that holds it.
expected_secrets = {
    'postgres': [('admin', 'admin')],
    'provision': [('admin', 'admin'), *((f'{owner}_{kind}',) * 2 for owner in owners for kind in ('runtime', 'migration'))],
    'rabbitmq': [('broker', '/etc/rabbitmq/conf.d/90-user.conf')],
    'redis': [('cache', 'cache')],
    'gateway': [('internal_hmac', 'internal_hmac')],
    'auth': [runtime['auth'], ('cache', 'cache'), ('internal_hmac', 'internal_hmac'),
             ('auth_jwt_private', 'auth_jwt_private'), ('auth_jwt_public', 'auth_jwt_public'),
             ('auth_turnstile', 'auth-config/devflow.turnstile.secret-key'),
             ('auth_github_client', 'auth-config/devflow.oauth.github.client-secret'),
             ('auth_mfa_keys', 'auth-config/devflow.auth.mfa.keys')],
    'board': [runtime['board'], *broker_client],
    'gitci': [runtime['gitci'], *broker_client, ('gitci_key', 'gitci_key')],
    'ai': [runtime['ai'], *broker_client],
    'notification': [runtime['notification'], *broker_client],
    **{'migrate-' + owner: [(owner + '_migration', 'db_password')] for owner in owners},
}
# Shorter than any generated credential, and without the characters of a URL with credentials.
plain_value = re.compile(r'[A-Za-z0-9 .:+_-]{0,31}')
smoke_project = re.compile(r'split-gate-a-[0-9a-f]{8}')
dns_name = re.compile(r'(?=.{4,100}$)([a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?\.)+[a-z]{2,24}')
peer_address = re.compile(r'(25[0-5]|2[0-4]\d|1?\d?\d)(\\\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}', re.ASCII)
commands = {'redis': ['redis-server', '/run/secrets/cache', '--save', '', '--appendonly', 'no',
                      '--maxmemory', '144mb', '--maxmemory-policy', 'noeviction'],
            **{'migrate-' + owner: ['migrate'] for owner in owners}}
entrypoints = {'provision': ['sh', '/provision.sh']}
readiness = ['CMD', 'curl', '-fsS', '--max-time', '4', 'http://localhost:8081/actuator/health/readiness']
healthchecks = {
    'postgres': ['CMD', 'pg_isready', '-h', 'localhost', '-U', 'postgres'],
    'rabbitmq': ['CMD', 'rabbitmq-diagnostics', '-q', 'check_running'],
    'redis': ['CMD-SHELL', 'REDISCLI_AUTH=$$(cut -d " " -f2 /run/secrets/cache) redis-cli ping | grep -qx PONG'],
    'gateway': readiness, **{owner: readiness for owner in owners}}


def reviewed_mount(name, mount):
    target = (mount.get('source'), mount.get('target'))
    if mount.get('type') == 'volume':
        return target == volume_mounts.get(name) and not mount.get('volume')
    return mount.get('type') == 'bind' and mount.get('read_only') is True and target in bind_mounts.get(name, ())


def public_origin(value):
    origin = re.fullmatch(r'https://([^:/?#@]+)(?::([0-9]{1,5}))?', value)
    return origin is not None and dns_name.fullmatch(origin[1]) is not None \
        and (origin[2] is None or 0 < int(origin[2]) < 65536)


def reviewed_value(project, name, key, value):
    # Each belongs to one service, and may be empty to keep the feature off.
    if key == 'GITCI_PUBLIC_BASE_URL':
        return name == 'gitci' and (value == '' or public_origin(str(value)))
    if key == 'DEVFLOW_SPLIT_TRUSTED_PROXIES':
        return name == 'gateway' and (value == '' or peer_address.fullmatch(str(value)) is not None)
    if key in {fixed for _, fixed in fixed_values}:
        return value == fixed_values.get((name, key))
    if key == 'FRONTEND_BASE_URL':
        return name == 'auth' and public_origin(str(value))
    if key == 'DEVFLOW_MOBILE_TURNSTILE_HOSTNAME':
        return name == 'auth' and (value == '' or dns_name.fullmatch(str(value)) is not None)
    if key == 'GITHUB_OAUTH_ENABLED':
        return name == 'auth' and value in ('true', 'false')
    if key == 'TURNSTILE_ENABLED':
        # Only the disposable smoke project, which has no internet access, may log in without the bot check.
        return name == 'auth' and (value == 'true' or value == 'false' and smoke_project.fullmatch(project) is not None)
    if key in ('DEVFLOW_SPLIT_JWT_KEY_ID', 'DEVFLOW_AUTH_MFA_ACTIVE_KEY', 'GITHUB_OAUTH_CLIENT_ID'):
        return name == 'auth' and plain_value.fullmatch(str(value)) is not None
    return key in settings and plain_value.fullmatch(str(value)) is not None


def secret_target(target):
    return target if target.startswith('/') else '/run/secrets/' + target


def check_policy(project, name, service):
    """Errors name the setting only. A refused value may be a credential."""
    if name not in memory_caps:
        raise ValueError(f'Unreviewed service: {name}')
    if (service.get('mem_limit') != str(memory_caps[name] * 1024 ** 2)
            or service.get('memswap_limit') not in (None, service['mem_limit'])):
        raise ValueError(f'Unreviewed memory cap: {name}')
    unknown = sorted({key for key, value in service.items() if value} - service_keys)
    if (unknown or set(service['security_opt']) != {'no-new-privileges:true'}
            or not set(service.get('cap_add') or []) <= extra_capabilities.get(name, set())):
        raise ValueError(f'Permissive container policy: {name} {unknown}')
    if (name in owners or name == 'gateway' or name.startswith('migrate-')) and service.get('read_only') is not True:
        raise ValueError(f'Root filesystem must be read-only: {name}')
    if not all(reviewed_mount(name, mount) for mount in service.get('volumes') or []):
        raise ValueError(f'Unsafe mount: {name}')
    for key, value in (service.get('environment') or {}).items():
        if not reviewed_value(project, name, key, value):
            raise ValueError(f'Unreviewed setting: {name} {key}')
    secrets = [(s['source'], secret_target(s.get('target') or s['source'])) for s in service.get('secrets') or []]
    if secrets != [(source, secret_target(target)) for source, target in expected_secrets[name]]:
        raise ValueError(f'Unexpected secrets for {name}')
    build = service.get('build') or {}
    if (set(build) - {'context', 'dockerfile', 'args'}
            or build.get('args', {}) not in ({}, {'MODULE': 'gateway' if name == 'gateway' else 'service-' + name})):
        raise ValueError(f'Unreviewed setting: {name} build')
    for key, value, reviewed in (('command', service.get('command'), commands),
                                 ('entrypoint', service.get('entrypoint'), entrypoints),
                                 ('healthcheck', (service.get('healthcheck') or {}).get('test'), healthchecks)):
        if (value or None) != reviewed.get(name):
            raise ValueError(f'Unreviewed setting: {name} {key}')


def check_definitions(config):
    if config.get('configs'):
        raise ValueError('Unreviewed configs')
    for name, volume in (config.get('volumes') or {}).items():
        reviewed = {source for source, _ in volume_mounts.values()}
        if name not in reviewed or volume != {'name': f"{config['name']}_{name}"}:
            raise ValueError(f'Unreviewed volume: {name}')
    for name, secret in (config.get('secrets') or {}).items():
        if set(secret) - {'name', 'file'} or secret.get('file') != str(secrets_directory / name):
            raise ValueError(f'Unreviewed secret source: {name}')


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
    if name == 'gateway' and set(service.get('networks', {})) != {'apps'}:
        raise ValueError('Gateway must only join the apps network')
    if name.startswith('migrate-') and set(service.get('depends_on', {})) != {'postgres'}:
        raise ValueError('Migration must be independent of offline provisioning')
    if name in owners or name.startswith('migrate-') or name == 'gateway':
        if name in owners and service['depends_on']['migrate-' + name]['condition'] != 'service_completed_successfully':
            raise ValueError('Missing migration barrier')
if services.get('provision', {}).get('profiles') != ['provision']:
    raise ValueError('Provision requires the provision profile exclusively')
if not set(owners).union({'gateway', 'postgres', 'rabbitmq', 'redis'}).issubset(services):
    raise ValueError('Missing split service')
for name, service in services.items():
    check_policy(config['name'], name, service)
check_definitions(config)
