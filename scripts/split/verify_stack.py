"""Reject unsafe rendered configuration before starting any container.

--web also accepts compose.split.web.yml: the TLS port, the demo inbox and attachment storage on loopback, and Auth's
way out to Turnstile. AI and Notification each have a network that is internal until the operator opens it.
On top of that it accepts compose.split.github-logs.yml and compose.split.github-app.yml: GitCI's way out to GitHub,
only with the files of the feature. compose.split.smtp.yml gives Notification the way out that Auth has, and both one
encrypted SMTP server with a password file.
--web --metrics also accepts compose.split.metrics.yml: Prometheus and Grafana on two more loopback ports.
--hosted [--metrics] is for compose.split.hosted.yml: one public host. It refuses every part that only a demo may use, and
it reads two files of SPLIT_SECRETS, the certificate and the Turnstile secret, to refuse a demo value in them.
"""
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys

hosted_mode = sys.argv[1:2] == ['--hosted']
web_mode = hosted_mode or sys.argv[1:2] == ['--web']
metrics_mode = web_mode and sys.argv[2:] == ['--metrics']
if sys.argv[1:] and not (web_mode and sys.argv[2:] in ([], ['--metrics'])):
    raise SystemExit('Usage: verify_stack.py [--web | --hosted [--metrics]]')
owners = {'auth': 4, 'board': 6, 'gitci': 4, 'ai': 3, 'notification': 3}
# Reviewed budget in MiB, design section 8. A new service needs its own entry.
memory_caps = {'postgres': 1280, 'rabbitmq': 512, 'redis': 192, 'gateway': 448, 'auth': 576, 'board': 640,
               'gitci': 512, 'ai': 640, 'notification': 448, 'provision': 128,
               **{'migrate-' + owner: 320 for owner in owners},
               **({'web': 64, 'mailpit': 64, 'minio': 384} if web_mode else {})}
extra_capabilities = {'postgres': {'CHOWN', 'DAC_OVERRIDE', 'FOWNER', 'SETGID', 'SETUID'}}
# Everything below lists what was reviewed. Any other setting is refused until it is added here.
service_keys = {'build', 'cap_add', 'cap_drop', 'command', 'depends_on', 'entrypoint', 'environment', 'healthcheck',
                'hostname', 'image', 'logging', 'mem_limit', 'memswap_limit', 'networks', 'profiles', 'pull_policy',
                'read_only', 'secrets', 'security_opt', 'stop_grace_period', 'tmpfs', 'user', 'volumes'}
if web_mode:
    service_keys.add('ports')
if hosted_mode:
    service_keys.add('restart')
    del memory_caps['mailpit']
scripts = Path(__file__).resolve().parent
secrets_directory = Path(os.path.abspath(os.environ.get('SPLIT_SECRETS') or '/nonexistent'))
volume_mounts = {'postgres': ('pgdata', '/var/lib/postgresql/data'), 'rabbitmq': ('rabbitdata', '/var/lib/rabbitmq'),
                 **({'minio': ('miniodata', '/data')} if web_mode else {})}
# The smoke overlays add files from the private secrets directory.
bind_mounts = {
    'provision': {(str(scripts / 'provision.sh'), '/provision.sh')},
    'gitci': {(str(secrets_directory / 'smoke-webhook'), '/run/secrets/smoke-webhook'),
              (str(secrets_directory / 'logs'), '/run/ci-logs')},
    'web': {(str(scripts.parents[1] / 'deploy/split/nginx-tls.conf'), '/etc/nginx/templates/default.conf.template')},
}
tunnel_mount = (str(scripts.parents[1] / 'deploy/split/nginx-tunnel.conf'), '/etc/nginx/templates/tunnel.conf.template')
if hosted_mode:
    bind_mounts['web'] |= {tunnel_mount, (str(scripts.parents[1] / 'deploy/split/nginx-files.conf'),
                                          '/etc/nginx/templates/files.conf.template')}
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
    'web': [('tls_fullchain', 'tls_fullchain.pem'), ('tls_privkey', 'tls_privkey.pem')],
    'mailpit': [],
    'minio': [('storage_access_key', 'storage_access_key'), ('storage_secret_key', 'storage_secret_key')],
    **{'migrate-' + owner: [(owner + '_migration', 'db_password')] for owner in owners},
}
if web_mode:
    expected_secrets['ai'].append(('ai_provider_key', 'ai_provider_key'))
    expected_secrets['notification'].append(('chat_webhook_key', 'chat_webhook_key'))
    expected_secrets['board'] += [('storage_access_key', 'board-config/devflow.storage.access-key'),
                                  ('storage_secret_key', 'board-config/devflow.storage.secret-key')]
    # The keys reach both sides as files. Nothing else about storage is a choice.
    fixed_values.update({
        ('board', 'SPRING_CONFIG_IMPORT'): 'configtree:/run/secrets/board-config/',
        ('board', 'STORAGE_ENABLED'): 'true',
        ('board', 'STORAGE_ENDPOINT'): 'http://minio:9000',
        ('minio', 'MINIO_ROOT_USER_FILE'): '/run/secrets/storage_access_key',
        ('minio', 'MINIO_ROOT_PASSWORD_FILE'): '/run/secrets/storage_secret_key',
        ('minio', 'MINIO_BROWSER'): 'off'})
# The networks with a way out, and the only services that may join each.
open_networks = {'edge': {'web'}, 'egress': {'auth'}, 'ai-egress': {'ai'}, 'chat-egress': {'notification'}, 'mail': {'auth', 'notification', 'mailpit'},
                 'storage': {'board', 'minio', 'web'}} if web_mode else {}
operator_networks = {'ai-egress', 'chat-egress'}
chat_key = '/run/secrets/chat_webhook_key'
# Nothing answers at the first address, and Notification must refuse the second one.
smoke_hosts = {'hooks.slack.com=2600::1', 'discord.com=10.0.0.1'}
# Alert emails go to the inbox next door only.
alert_mail = {'MAIL_HOST': ('', 'mailpit'), 'MAIL_PORT': ('1025',), 'MAIL_STARTTLS': ('false',)}
closed_members = {'web': {'apps', 'edge', 'storage'}, 'mailpit': {'mail'}, 'minio': {'storage'}}
# MinIO itself stays unpublished, see its comment in compose.split.web.yml.
loopback_targets = {'web': [443, 9000], 'mailpit': [8025]} if web_mode else {}
users = {'web': '101:101', 'mailpit': '65534:65534', 'minio': '10001:10001'}
if hosted_mode:
    loopback_targets = {'web': [443]}
    del users['mailpit']
# Shorter than any generated credential, and without the characters of a URL with credentials.
plain_value = re.compile(r'[A-Za-z0-9 .:+_-]{0,31}')
smoke_project = re.compile(r'split-gate-a-[0-9a-f]{8}')
dns_name = re.compile(r'(?=.{4,100}$)([a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?\.)+[a-z]{2,24}')
# Storage answers in plain HTTP, so its name must be one that never leaves the machine.
local_origin = re.compile(r'http://([a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?\.)+localhost:[1-9][0-9]{3,4}')
# The characters and names of a Spring cron, so that no other word passes.
cron_field = r'(?:[0-9*?/,#LW-]|SUN|MON|TUE|WED|THU|FRI|SAT|JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC){1,20}'
scan_cron = re.compile(rf'{cron_field}( {cron_field}){{5}}')
# A region and a place, so that no other word passes.
time_zone = re.compile(r'UTC|(Africa|America|Antarctica|Asia|Atlantic|Australia|Europe|Indian|Pacific)'
                       r'(/[A-Z][A-Za-z_-]{1,29}){1,2}')
# A provider key pasted here is refused, also between the slashes of a model name: a long name needs short words.
ai_name = r'(?:[A-Za-z0-9.:_-]{1,31}|(?:[A-Za-z0-9]{1,10}[.:_-]){1,12}[A-Za-z0-9]{1,10})'
ai_model = re.compile(rf'({ai_name}(/{ai_name}){{0,2}})?')
ai_models = {'GEMINI_MODEL', 'OPENAI_MODEL', 'AI_CHAT_MODEL', 'AI_QA_MODEL', 'AI_BREAKDOWN_MODEL',
             'AI_CI_SUMMARY_MODEL', *(f'DEVFLOW_AI_{feature}_MODEL' for feature in
                                      ('SUGGESTEDFIX', 'AICHECKLIST', 'TASKSUMMARY', 'BOARDDRAFT'))}
# The AI client adds /v1 itself.
base_path = re.compile(r'(?!.*/v1/?$)(/[A-Za-z0-9._-]{1,31}){0,3}')
mail_login = re.compile(r'[A-Za-z0-9._+-]{1,31}(@[a-z0-9.-]{4,100})?')
mail_sender = re.compile(r'(?:[A-Za-z0-9 ._-]{1,40} <([^<>]+)>|([^<> ]+))')
release_image = re.compile(r'devflow-split-([a-z]+):[0-9a-f]{12}')
pinned_image = re.compile(r'[a-z0-9./-]+(:[A-Za-z0-9._-]+)?@sha256:[0-9a-f]{64}')
site_key = re.compile(r'[0-9]x[0-9A-Za-z_-]{20,30}')
apps_prefix = re.compile(r'(10|172\.(1[6-9]|2\d|3[01])|192\.168)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){1,2}', re.ASCII)
peer_address = re.compile(r'(25[0-5]|2[0-4]\d|1?\d?\d)(\\\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}', re.ASCII)
commands = {'redis': ['redis-server', '/run/secrets/cache', '--save', '', '--appendonly', 'no',
                      '--maxmemory', '144mb', '--maxmemory-policy', 'noeviction'],
            'mailpit': ['--smtp-disable-rdns', '--max', '200'],
            **{'migrate-' + owner: ['migrate'] for owner in owners}}
entrypoints = {'provision': ['sh', '/provision.sh'],
               'auth': ['java', '-Djava.security.properties=/opt/devflow/split-dns.security',
                        '-XX:+ExitOnOutOfMemoryError', '-XX:MaxRAMPercentage=35', '-XX:ActiveProcessorCount=2',
                        '-jar', '/opt/devflow/boot.jar']}
readiness = ['CMD', 'curl', '-fsS', '--max-time', '4', 'http://localhost:8081/actuator/health/readiness']
healthchecks = {
    'postgres': ['CMD', 'pg_isready', '-h', 'localhost', '-U', 'postgres'],
    'rabbitmq': ['CMD', 'rabbitmq-diagnostics', '-q', 'check_running'],
    'redis': ['CMD-SHELL', 'REDISCLI_AUTH=$$(cut -d " " -f2 /run/secrets/cache) redis-cli ping | grep -qx PONG'],
    'web': ['CMD', 'curl', '-fsSk', '--max-time', '4', '-o', '/dev/null', 'https://localhost/'],
    'mailpit': ['CMD', '/mailpit', 'readyz'],
    'minio': ['CMD', 'wget', '-qO', '/dev/null', 'http://127.0.0.1:9000/minio/health/ready'],
    'gateway': readiness, **{owner: readiness for owner in owners}}
user_id = r'[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}'
mcp_users = re.compile(rf'\s*(\*|{user_id}(\s*,\s*{user_id})*)?\s*', re.IGNORECASE)


if metrics_mode:
    root = scripts.parents[1]
    memory_caps.update({'prometheus': 256, 'grafana': 256})  # Together the metrics budget of section 8.
    users.update({'prometheus': '65534:65534', 'grafana': '472:0'})
    volume_mounts['prometheus'] = ('promdata', '/prometheus')
    bind_mounts['prometheus'] = {(str(root / 'infra/split/prometheus.yml'), '/etc/prometheus/prometheus.yml')}
    bind_mounts['grafana'] = {(str(root / 'infra/grafana/provisioning'), '/etc/grafana/provisioning'),
                              (str(root / 'infra/split/grafana'), '/etc/grafana/dashboards')}
    expected_secrets.update({'prometheus': [], 'grafana': [('grafana_admin_password', 'grafana_admin_password')]})
    fixed_values.update({('grafana', key): value for key, value in {
        'GF_SECURITY_ADMIN_USER': 'admin',
        'GF_SECURITY_ADMIN_PASSWORD__FILE': '/run/secrets/grafana_admin_password',
        'GF_USERS_ALLOW_SIGN_UP': 'false',
        'GF_ANALYTICS_REPORTING_ENABLED': 'false',
        'GF_ANALYTICS_CHECK_FOR_UPDATES': 'false',
        'GF_ANALYTICS_CHECK_FOR_PLUGIN_UPDATES': 'false',
        'GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH': '/etc/grafana/dashboards/devflow-split.json'}.items()})
    open_networks['monitor'] = {'prometheus', 'grafana'}
    closed_members.update({'prometheus': {'apps', 'monitor'}, 'grafana': {'monitor'}})
    loopback_targets.update({'prometheus': [9090], 'grafana': [3000]})
    commands['prometheus'] = ['--config.file=/etc/prometheus/prometheus.yml', '--storage.tsdb.path=/prometheus',
                              '--storage.tsdb.retention.time=24h', '--storage.tsdb.retention.size=256MB']
    healthchecks.update({
        'prometheus': ['CMD', 'wget', '-q', '--spider', 'http://localhost:9090/-/ready'],
        'grafana': ['CMD', 'wget', '-q', '--spider', 'http://localhost:3000/api/health']})


def reviewed_mount(name, mount):
    target = (mount.get('source'), mount.get('target'))
    if mount.get('type') == 'volume':
        return target == volume_mounts.get(name) and not mount.get('volume')
    return mount.get('type') == 'bind' and mount.get('read_only') is True and target in bind_mounts.get(name, ())


def public_origin(value):
    origin = re.fullmatch(r'https://([^:/?#@]+)(?::([0-9]{1,5}))?', value)
    return origin is not None and dns_name.fullmatch(origin[1]) is not None \
        and (origin[2] is None or 0 < int(origin[2]) < 65536)


def reviewed_ai_url(value):
    """The provider key travels to this address: over TLS, or in clear text to a private address only."""
    private = re.fullmatch(r'http://([0-9.]{7,15}):([1-9][0-9]{1,4})', value)
    if private:
        try:
            address = ipaddress.IPv4Address(private[1])
        except ValueError:
            return False
        return int(private[2]) < 65536 and any(address in ipaddress.ip_network(block) for block in
                                               ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16'))
    parts = re.fullmatch(r'(https://[^/]+)(/.*)?', value)
    return parts is not None and public_origin(parts[1]) and base_path.fullmatch(parts[2] or '') is not None


def reviewed_smtp(key, value):
    """One server with a sign-in, for Auth and Notification alike."""
    if key == 'MAIL_HOST':
        return dns_name.fullmatch(value) is not None
    if key == 'MAIL_PORT':
        return re.fullmatch(r'[1-9][0-9]{1,4}', value) is not None
    if key == 'MAIL_STARTTLS':
        return value == 'true'
    if key == 'MAIL_USERNAME':
        return mail_login.fullmatch(value) is not None
    sender = mail_sender.fullmatch(value)
    address = sender and (sender[1] or sender[2])
    return bool(address) and '@' in address and mail_login.fullmatch(address) is not None


def reviewed_value(project, name, key, value):
    if smtp and name in ('auth', 'notification') and key in smtp_settings:
        return reviewed_smtp(key, str(value))
    if key in ai_models:
        return name == 'ai' and ai_model.fullmatch(str(value)) is not None
    if key == 'OPENAI_BASE_URL':
        return name == 'ai' and reviewed_ai_url(str(value))
    if key == 'AI_STRUCTURED_OUTPUT_ENABLED':
        return name == 'ai' and value in ('true', 'false')
    if key == 'DEVFLOW_EDGE_HOST':
        return name == 'web' and dns_name.fullmatch(str(value)) is not None
    if key == 'DEVFLOW_ALLOWED_ORIGINS':
        return name == 'gateway' and public_origin(str(value))
    if key == 'DEVFLOW_FILES_HOST':
        return hosted_mode and name == 'web' and dns_name.fullmatch(str(value)) is not None
    if key == 'NOTIFICATION_PUSH_ENABLED':
        return hosted_mode and name == 'notification' and value in ('true', 'false')
    if key in ('STORAGE_PUBLIC_ENDPOINT', 'DEVFLOW_STORAGE_ORIGIN'):
        owner = 'board' if key == 'STORAGE_PUBLIC_ENDPOINT' else 'web'
        if hosted_mode:
            return name == owner and public_origin(str(value))
        return web_mode and name == owner and local_origin.fullmatch(str(value)) is not None
    if key == 'MINIO_API_CORS_ALLOW_ORIGIN':
        return web_mode and name == 'minio' and public_origin(str(value))
    # Each belongs to one service, and may be empty to keep the feature off.
    if key == 'GITCI_PUBLIC_BASE_URL':
        return name == 'gitci' and (value == '' or public_origin(str(value)))
    if key == 'DEVFLOW_GITCI_RESOLUTIONS_ENABLED':
        return name == 'gitci' and value in ('true', 'false')
    if key == 'DEVFLOW_SPLIT_TRUSTED_PROXIES':
        return name == 'gateway' and (value == '' or peer_address.fullmatch(str(value)) is not None)
    if key in {fixed for _, fixed in fixed_values}:
        return value == fixed_values.get((name, key))
    if key == 'AI_PROVIDER':
        return name == 'ai' and value in ('gemini', 'openai', 'deterministic')
    if key in ('AI_RISK_SCAN_ENABLED', 'DEVFLOW_AI_OUTCOMES_ENABLED', 'DEVFLOW_AI_AUTO_ANALYSIS_ENABLED',
               'AI_CHAT_HISTORY_ENABLED'):
        return name == 'ai' and value in ('true', 'false')
    if key == 'AI_DEFAULT_TIME_ZONE':
        return name == 'ai' and time_zone.fullmatch(str(value)) is not None
    if key == 'AI_RISK_SCAN_CRON':
        return name == 'ai' and scan_cron.fullmatch(str(value)) is not None
    if key == 'FRONTEND_BASE_URL':
        return name in ('auth', 'notification') and public_origin(str(value))
    if name == 'notification' and key in alert_mail:
        return str(value) in alert_mail[key]
    if key == 'CHAT_WEBHOOK_KEY_FILE':
        return web_mode and name == 'notification' and value in ('', chat_key)
    if key == 'DEVFLOW_MOBILE_TURNSTILE_HOSTNAME':
        return name == 'auth' and (value == '' or dns_name.fullmatch(str(value)) is not None)
    if key == 'MCP_APPROVED_USERS':
        return name == 'auth' and mcp_users.fullmatch(str(value)) is not None
    if key in ('GITHUB_OAUTH_ENABLED', 'MAIL_STARTTLS', 'REGISTRATION_MX_CHECK_ENABLED'):
        return name == 'auth' and value in ('true', 'false')
    if key == 'MAIL_HOST':
        return name == 'auth' and (value in ('', 'mailpit') or dns_name.fullmatch(str(value)) is not None)
    if key == 'MAIL_PORT':
        return name == 'auth' and re.fullmatch(r'[1-9][0-9]{1,4}', str(value)) is not None
    if key == 'TURNSTILE_ENABLED':
        # Only the disposable smoke project, which has no internet access, may log in without the bot check.
        return name == 'auth' and (value == 'true' or value == 'false' and smoke_project.fullmatch(project) is not None
                                   and 'egress' not in services['auth'].get('networks', {}))
    if key in ('DEVFLOW_SPLIT_JWT_KEY_ID', 'DEVFLOW_AUTH_MFA_ACTIVE_KEY', 'GITHUB_OAUTH_CLIENT_ID'):
        return name == 'auth' and plain_value.fullmatch(str(value)) is not None
    return key in settings and plain_value.fullmatch(str(value)) is not None



def smoke_without_chat(project):
    """The disposable smoke project may use the key without a way out, to see that nothing leaves."""
    return (web_mode and smoke_project.fullmatch(project) is not None
            and config['networks'].get('chat-egress', {}).get('internal') is True)


def secret_target(target):
    return target if target.startswith('/') else '/run/secrets/' + target


def check_policy(project, name, service):
    """Errors name the setting only. A refused value may be a credential."""
    if name not in memory_caps:
        raise ValueError(f'Unreviewed service: {name}')
    if (service.get('mem_limit') != str(memory_caps[name] * 1024 ** 2)
            or service.get('memswap_limit') not in (None, service['mem_limit'])):
        raise ValueError(f'Unreviewed memory cap: {name}')
    unknown = {key for key, value in service.items() if value} - service_keys
    if name == 'notification' and smoke_without_chat(project) and set(service.get('extra_hosts') or []) == smoke_hosts:
        unknown.discard('extra_hosts')
    if (unknown or set(service['security_opt']) != {'no-new-privileges:true'}
            or not set(service.get('cap_add') or []) <= extra_capabilities.get(name, set())):
        raise ValueError(f'Permissive container policy: {name} {sorted(unknown)}')
    if name in users and service.get('user') != users[name]:
        raise ValueError(f'Unreviewed user: {name}')
    if (name in owners or name in ('gateway', *users) or name.startswith('migrate-')) and service.get('read_only') is not True:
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
    args = build.get('args', {})
    if name == 'web':
        reviewed_args = set(args) == {'VITE_TURNSTILE_SITE_KEY'} and site_key.fullmatch(args['VITE_TURNSTILE_SITE_KEY'])
    else:
        reviewed_args = args in ({}, {'MODULE': 'gateway' if name == 'gateway' else 'service-' + name})
    if set(build) - {'context', 'dockerfile', 'args'} or not reviewed_args:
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


def check_networks(config):
    for name, network in config['networks'].items():
        if name not in open_networks:
            if not network.get('internal'):
                raise ValueError('All split networks must be internal')
            continue
        if name in operator_networks:
            # Internal until the operator opens it.
            if set(network) - {'name', 'ipam', 'internal'} or network.get('ipam'):
                raise ValueError(f'Unreviewed network: {name}')
            continue
        # A published port answers without masquerading, and neither web nor the inbox opens connections itself.
        options = {'com.docker.network.bridge.enable_ip_masquerade': 'false'} if name != 'egress' else {}
        if (set(network) - {'name', 'ipam', 'driver_opts'} or network.get('ipam')
                or (network.get('driver_opts') or {}) != options):
            raise ValueError(f'Unreviewed network: {name}')
    for name, service in config['services'].items():
        joined = set(service.get('networks', {}))
        if hosted_mode and 'mail' in joined:
            raise ValueError(f'Unreviewed network for {name}')
        if any(name not in members for network, members in open_networks.items() if network in joined):
            raise ValueError(f'Unreviewed network for {name}')
        if joined != closed_members.get(name, joined):
            raise ValueError(f'Unreviewed network for {name}')


def check_hosted(name, service):
    """What must hold on a machine that nobody watches: exact images, a restart after a crash and bounded logs."""
    one_shot = name == 'provision' or name.startswith('migrate-')
    if service.get('restart') != (None if one_shot else 'unless-stopped'):
        raise ValueError(f'Unreviewed restart policy: {name}')
    image = str(service.get('image'))
    own = release_image.fullmatch(image)
    if not pinned_image.fullmatch(image) and not (own and own[1] == name.removeprefix('migrate-')):
        raise ValueError(f'Image is not pinned: {name}')
    logging = service.get('logging') or {}
    if logging.get('driver') != 'json-file' or logging.get('options') != {'max-size': '10m', 'max-file': '3'}:
        raise ValueError(f'Unbounded log: {name}')


def is_local(host):
    return host.endswith('.localhost')


def is_reserved(host):
    """No public DNS ever answers for these names (RFC 6761), so nobody outside this machine can be sent there."""
    return is_local(host) or host.endswith('.test')


def behind_tunnel():
    return any((mount.get('source'), mount.get('target')) == tunnel_mount for mount in services['web'].get('volumes') or [])


def edge_port(name, service):
    """The one public port. Loopback behind a tunnel, and for a name that exists on this machine only."""
    ports = service.get('ports') or []
    port = ports[0] if len(ports) == 1 else {}
    host = str(service['environment'].get('DEVFLOW_EDGE_HOST'))
    private = behind_tunnel() or is_reserved(host)
    return (set(port) == {'mode', 'host_ip', 'target', 'published', 'protocol'} and port['target'] == 443
            and port['protocol'] == 'tcp' and port['host_ip'] == ('127.0.0.1' if private else '0.0.0.0')
            and re.fullmatch(r'[1-9][0-9]{2,4}' if private else '443', str(port['published'])) is not None)


def loopback_ports(name, service):
    ports = service.get('ports') or []
    if hosted_mode and name == 'web':
        return edge_port(name, service)
    return (sorted(port.get('target', 0) for port in ports) == loopback_targets[name]
            and all(set(port) == {'mode', 'host_ip', 'target', 'published', 'protocol'}
                    and port['host_ip'] == '127.0.0.1' and port['protocol'] == 'tcp'
                    and re.fullmatch(r'[1-9][0-9]{3,4}', str(port['published'])) is not None for port in ports))


def published(service, target):
    [port] = [str(port['published']) for port in service['ports'] if port['target'] == target]
    return port


def check_web(config):
    """The edge and the services behind it must agree on the address, the origin and the bot check."""
    web, gateway, auth, notification = (services[name] for name in ('web', 'gateway', 'auth', 'notification'))
    [subnet] = config['networks']['apps']['ipam'].get('config') or [{}]
    prefix = str(subnet.get('subnet', '')).removesuffix('.0/24')
    if not apps_prefix.fullmatch(prefix) or prefix.count('.') != 2 or subnet != {
            'subnet': prefix + '.0/24', 'ip_range': prefix + '.128/25'}:
        raise ValueError('Unreviewed network range: apps')
    address = prefix + '.10'
    if (web['networks']['apps'] or {}) != {'ipv4_address': address}:
        raise ValueError('Unreviewed web address')
    if gateway['environment'].get('DEVFLOW_SPLIT_TRUSTED_PROXIES') != address.replace('.', r'\.'):
        raise ValueError('The trusted proxy must be the web address')
    host = web['environment']['DEVFLOW_EDGE_HOST']
    # A browser leaves port 443 out of an origin. The public side of a tunnel is always 443.
    plain = hosted_mode and (behind_tunnel() or published(web, 443) == '443')
    port = '' if plain else ':' + published(web, 443)
    origin = f'https://{host}{port}'
    if (gateway['environment'].get('DEVFLOW_ALLOWED_ORIGINS') != origin
            or any(service['environment'].get('FRONTEND_BASE_URL') != origin for service in (auth, notification))):
        raise ValueError('Gateway, Auth and Notification must use the public origin of web')
    # Cloudflare publishes these keys, so anybody passes the bot check with them.
    if re.match(r'[123]x0{10}', web['build']['args']['VITE_TURNSTILE_SITE_KEY']) and not is_local(host):
        raise ValueError('A published Turnstile test key is only for localhost')
    storage, board = services['minio'], services['board']
    files = web['environment']['DEVFLOW_STORAGE_ORIGIN']
    files_host, _, files_port = files.removeprefix('http://').rpartition(':')
    if hosted_mode:
        files_host = web['environment'].get('DEVFLOW_FILES_HOST', '')
        if files != f'https://{files_host}{port}':
            raise ValueError('Board and web must use one storage origin, on a host name apart from the application')
    # HSTS of the application's host covers its subdomains, so storage needs a name outside it.
    if (board['environment'].get('STORAGE_PUBLIC_ENDPOINT') != files or not hosted_mode and files_port != published(web, 9000)
            or files_host == host or files_host.endswith('.' + host)):
        raise ValueError('Board and web must use one storage origin, on a host name apart from the application')
    if storage['environment'].get('MINIO_API_CORS_ALLOW_ORIGIN') != origin:
        raise ValueError('Storage must allow the public origin of web only')
    mail = auth['environment']
    # Verification and reset links are credentials, so they travel in clear text only to the inbox next door.
    if mail.get('MAIL_STARTTLS') == 'false' and mail.get('MAIL_HOST') not in ('', 'mailpit'):
        raise ValueError('Plain SMTP is only for the local inbox')
    if smtp and any(mail.get(key) != notification['environment'].get(key) for key in smtp_settings):
        raise ValueError('Auth and Notification must use one SMTP server')
    if mail.get('REGISTRATION_MX_CHECK_ENABLED') == 'false' and not is_local(host):
        raise ValueError('A public host must keep the mail domain check')
    if not is_local(host):
        check_public_host(host, files_host)

    # An open network without the feature is a way out for nothing, and the feature without it only queues.
    uses_key = notification['environment'].get('CHAT_WEBHOOK_KEY_FILE') == chat_key
    is_open = not config['networks']['chat-egress'].get('internal')
    if uses_key != is_open and not (uses_key and smoke_without_chat(config['name'])):
        raise ValueError('Chat webhooks need their key and an open chat-egress together')


def check_public_host(host, files_host):
    """Every part that makes a demo easy and a public host unsafe or dishonest."""
    # Anybody who can open the inbox can use the links in it, and without a server nobody can confirm an address.
    if 'mailpit' in services or not smtp:
        raise ValueError('The demo inbox is only for localhost: a public host needs an SMTP server')
    if services['ai']['environment'].get('SPLIT_AI_DETERMINISTIC_FIXTURE') == 'true':
        raise ValueError('Made-up CI summaries are only for localhost')
    if not hosted_mode:
        raise ValueError('A public host needs compose.split.hosted.yml')
    try:
        secret = (secrets_directory / 'auth_turnstile').read_text().strip()
    except (OSError, UnicodeDecodeError):
        raise ValueError('auth_turnstile cannot be read') from None
    # Cloudflare publishes these secrets. The first kind accepts everybody.
    if re.match(r'[123]x0{10}', secret):
        raise ValueError('A published Turnstile test secret is only for localhost')
    check_certificate([host, files_host])


def check_certificate(hosts):
    """Browsers and the mobile app must trust it. Only the way from cloudflared to web may use a local one."""
    chain, key = secrets_directory / 'tls_fullchain', secrets_directory / 'tls_privkey'

    def openssl(*args):
        environment = {name: value for name, value in os.environ.items() if not name.startswith('SSL_CERT_')}
        return subprocess.run(['openssl', *args], capture_output=True, text=True, env=environment, stdin=subprocess.DEVNULL)

    if openssl('x509', '-in', str(chain), '-noout', '-checkend', str(24 * 3600)).returncode:
        raise ValueError('The certificate cannot be read or ends within a day')
    public = openssl('x509', '-in', str(chain), '-noout', '-pubkey').stdout
    if not public or openssl('pkey', '-in', str(key), '-pubout').stdout != public:
        raise ValueError('The certificate and its private key do not belong together')
    trust = []
    if behind_tunnel():
        trust = ['-CAfile', str(chain)]
    elif all(is_reserved(host) for host in hosts) and os.environ.get('DEVFLOW_REHEARSAL_CA'):
        trust = ['-CAfile', os.environ['DEVFLOW_REHEARSAL_CA']]
    for host in hosts:
        if openssl('verify', '-purpose', 'sslserver', '-verify_hostname', host, *trust, '-untrusted', str(chain),
                   str(chain)).returncode:
            raise ValueError('The certificate is self-signed, incomplete or for another host name')


def allow_github_logs():
    """The setting, the token file and the way out come together. Without the setting the other two are refused."""
    if 'egress' not in services['gitci'].get('networks', {}):
        raise ValueError('GitHub logs need the egress network')
    fixed_values['gitci', github_logs] = '/run/secrets/gitci_github_logs'
    expected_secrets['gitci'].append(('gitci_github_logs', 'gitci_github_logs'))
    open_networks['egress'].add('gitci')


def allow_github_app():
    """As for the logs. The App ID and the bindings are in a file, because their keys hold repository IDs."""
    if 'egress' not in services['gitci'].get('networks', {}):
        raise ValueError('The GitHub App needs the egress network')
    fixed_values.update({('gitci', github_app): '/run/secrets/gitci_github_app_key',
                         ('gitci', 'DEVFLOW_GITCI_PULLREQUESTAPP_ENABLED'): 'true',
                         ('gitci', 'SPRING_CONFIG_IMPORT'): 'file:/run/secrets/gitci_github_app.properties'})
    expected_secrets['gitci'] += [('gitci_github_app', 'gitci_github_app.properties'),
                                  ('gitci_github_app_key', 'gitci_github_app_key')]
    open_networks['egress'].add('gitci')


def allow_smtp():
    """Both services sign in with one password file. Without the setting the file and the way out are refused."""
    if 'egress' not in services['notification'].get('networks', {}):
        raise ValueError('SMTP needs the egress network')
    for name in ('auth', 'notification'):
        fixed_values[name, smtp_password] = '/run/secrets/smtp_password'
        expected_secrets[name].append(('smtp_password', 'smtp_password'))
    open_networks['egress'].add('notification')


config = json.load(sys.stdin)
services = config['services']
github_logs = 'SPLIT_GITCI_GITHUB_LOG_TOKENS_FILE'
if web_mode and github_logs in (services.get('gitci', {}).get('environment') or {}):
    allow_github_logs()
github_app = 'DEVFLOW_GITCI_PULLREQUESTAPP_PRIVATEKEYFILE'
if web_mode and github_app in (services.get('gitci', {}).get('environment') or {}):
    allow_github_app()
smtp_password = 'MAIL_PASSWORD_FILE'
smtp_settings = ('MAIL_HOST', 'MAIL_PORT', 'MAIL_STARTTLS', 'MAIL_USERNAME', 'MAIL_FROM')
smtp = web_mode and all(smtp_password in (services.get(name, {}).get('environment') or {})
                        for name in ('auth', 'notification'))
if smtp:
    allow_smtp()
check_networks(config)
for name, service in services.items():
    exposed = not loopback_ports(name, service) if name in loopback_targets else service.get('ports')
    if exposed or service.get('network_mode') or not service.get('mem_limit'):
        raise ValueError(f'Unexpected exposure or missing memory cap: {name}')
    if 'ALL' not in service.get('cap_drop', []) or 'no-new-privileges:true' not in service.get('security_opt', []):
        raise ValueError(f'Missing container hardening: {name}')
    if hosted_mode:
        check_hosted(name, service)
    if name == 'gateway' and set(service.get('networks', {})) != {'apps'}:
        raise ValueError('Gateway must only join the apps network')
    if name.startswith('migrate-') and set(service.get('depends_on', {})) != {'postgres'}:
        raise ValueError('Migration must be independent of offline provisioning')
    if name in owners or name.startswith('migrate-') or name == 'gateway':
        if name in owners and service['depends_on']['migrate-' + name]['condition'] != 'service_completed_successfully':
            raise ValueError('Missing migration barrier')
if services.get('provision', {}).get('profiles') != ['provision']:
    raise ValueError('Provision requires the provision profile exclusively')
if not set(owners).union({'gateway', 'postgres', 'rabbitmq', 'redis'}, users if web_mode else ()).issubset(services):
    raise ValueError('Missing split service')
for name, service in services.items():
    check_policy(config['name'], name, service)
check_definitions(config)
if web_mode:
    check_web(config)
