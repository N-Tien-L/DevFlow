"""Check the settings and secret files of a public host. Messages name a setting or a file, never its value.

hosted_env.py ENV_FILE SECRETS_DIR           list every problem, exit 1 if there is one
hosted_env.py ENV_FILE SECRETS_DIR --emit    then write the settings, NUL-separated, for scripts/split/hosted.sh
"""
from pathlib import Path
import re
import stat
import sys

TEMPLATE = Path(__file__).resolve().parents[2] / 'deploy/split/hosted.env.example'
LINE = re.compile(r'([A-Z][A-Z0-9_]*)=(.*)')
HOST = re.compile(r'(?=.{4,100}$)([a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?\.)+[a-z]{2,24}')
SWITCHES = {'DEVFLOW_TUNNEL', 'GITHUB_OAUTH_ENABLED', 'DEVFLOW_GITHUB_APP', 'DEVFLOW_GITHUB_LOGS', 'AI_RISK_SCAN_ENABLED',
            'DEVFLOW_CHAT_WEBHOOKS', 'NOTIFICATION_PUSH_ENABLED', 'DEVFLOW_METRICS', 'AI_CHAT_HISTORY_ENABLED',
            'NOTIFICATION_DEADLINE_DIGEST_ENABLED'}
REQUIRED = ('DEVFLOW_EDGE_HOST', 'DEVFLOW_FILES_HOST', 'DEVFLOW_TURNSTILE_SITE_KEY', 'DEVFLOW_MAIL_HOST',
            'DEVFLOW_MAIL_USERNAME', 'DEVFLOW_MAIL_FROM')
# RFC 2606 and the words of the template. Nothing real is called like that.
EXAMPLE = re.compile(r'example|change.?me|your[-_ ]|placeholder|<[a-z -]+>$', re.IGNORECASE)
TEST_KEY = re.compile(r'[123]x0{10}')
# Files that hosted.sh generates, and the shortest content that openssl rand can have given them.
GENERATED = {'admin': 64, **{f'{owner}_{kind}': 64 for owner in ('auth', 'board', 'gitci', 'ai', 'notification')
                             for kind in ('runtime', 'migration')},
             'broker': 64, 'broker_password': 64, 'cache': 64, 'internal_hmac': 64, 'gitci_key': 44, 'auth_mfa_keys': 44,
             'auth_jwt_private': 40, 'auth_jwt_public': 40, 'storage_access_key': 32, 'storage_secret_key': 40,
             'chat_webhook_key': 44, 'replay_token': 64}


def read_settings(path):
    """Values are taken as they are: no quotes, no variables, no commands."""
    settings, problems = {}, []
    for number, line in enumerate(Path(path).read_text().splitlines(), 1):
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        match = LINE.fullmatch(line.rstrip())
        if not match:
            problems.append(f'line {number}: not NAME=value')
        elif match[1] in settings:
            problems.append(f'{match[1]}: set twice')
        else:
            settings[match[1]] = match[2].strip()
    return settings, problems


def is_local(host):
    return host.endswith('.localhost')


def check_settings(settings, known):
    problems = [f'{name}: unknown setting' for name in settings if name not in known]
    local = is_local(settings.get('DEVFLOW_EDGE_HOST', ''))
    for name in REQUIRED:
        if not settings.get(name):
            problems.append(f'{name}: missing')
    for name, value in settings.items():
        if re.search(r'''["'$`\\\x00-\x1f]''', value):
            problems.append(f'{name}: write the value without quotes, $ and other shell characters')
        elif value and EXAMPLE.search(value):
            problems.append(f'{name}: still the example value')
        if name in SWITCHES and value not in ('', 'true', 'false'):
            problems.append(f'{name}: must be true or false')
        if name in ('DEVFLOW_EDGE_HOST', 'DEVFLOW_FILES_HOST') and value and not HOST.fullmatch(value):
            problems.append(f'{name}: must be a host name in lower case, without https:// and port')
    app, files = settings.get('DEVFLOW_EDGE_HOST', ''), settings.get('DEVFLOW_FILES_HOST', '')
    if app and (files == app or files.endswith('.' + app)):
        problems.append('DEVFLOW_FILES_HOST: must not be DEVFLOW_EDGE_HOST or a name below it')
    if TEST_KEY.match(settings.get('DEVFLOW_TURNSTILE_SITE_KEY', '')) and not local:
        problems.append('DEVFLOW_TURNSTILE_SITE_KEY: a published test key lets every bot in')
    if settings.get('DEVFLOW_AI_PROVIDER', '') not in ('', 'gemini', 'openai', 'deterministic'):
        problems.append('DEVFLOW_AI_PROVIDER: must be gemini, openai or deterministic')
    if settings.get('GITHUB_OAUTH_ENABLED') == 'true' and not settings.get('GITHUB_OAUTH_CLIENT_ID'):
        problems.append('GITHUB_OAUTH_CLIENT_ID: missing, but GITHUB_OAUTH_ENABLED is true')
    port = settings.get('DEVFLOW_EDGE_PORT', '')
    if port and not re.fullmatch(r'[1-9][0-9]{2,4}', port):
        problems.append('DEVFLOW_EDGE_PORT: not a port')
    elif port not in ('', '443') and settings.get('DEVFLOW_TUNNEL') != 'true' and not app.endswith(('.localhost', '.test')):
        problems.append('DEVFLOW_EDGE_PORT: a public host uses 443')
    return problems


def check_secrets(settings, folder):
    problems, folder = [], Path(folder)
    if not folder.is_dir():
        return ['secrets directory: missing, run hosted.sh init']
    if stat.S_IMODE(folder.parent.stat().st_mode) & 0o077:
        problems.append('the directory above the secrets must be private (chmod 700)')
    local = is_local(settings.get('DEVFLOW_EDGE_HOST', ''))

    def content(name):
        path = folder / name
        try:
            return path.read_bytes().strip() if path.is_file() else b''
        except OSError:
            return b''

    def on(name, default='false'):
        return (settings.get(name) or default) == 'true'
    for name, shortest in GENERATED.items():
        if not content(name):
            problems.append(f'secrets/{name}: missing. Restore it from your copy; a new one does not fit existing data')
        elif len(content(name)) < shortest or len(set(content(name))) < 8:
            problems.append(f'secrets/{name}: too weak')
    # The shortest value that each provider hands out is longer than this.
    supplied = {'auth_turnstile': 20, 'smtp_password': 8}
    if on('GITHUB_OAUTH_ENABLED'):
        supplied['auth_github_client'] = 20
    if on('DEVFLOW_GITHUB_APP'):
        supplied.update(gitci_github_app=20, gitci_github_app_key=100)
    if on('DEVFLOW_GITHUB_LOGS'):
        supplied['gitci_github_logs'] = 40
    if on('DEVFLOW_METRICS', 'true'):
        supplied['grafana_admin_password'] = 16
    if content('ai_provider_key'):
        supplied['ai_provider_key'] = 20
    if not (on('DEVFLOW_TUNNEL') or local):
        supplied.update(tls_fullchain=200, tls_privkey=100)
    for name, shortest in supplied.items():
        value = content(name).decode(errors='replace')
        if not value:
            problems.append(f'secrets/{name}: missing')
        elif EXAMPLE.search(value) and not name.startswith('tls_'):
            problems.append(f'secrets/{name}: still the example value')
        elif len(value) < shortest or len(set(value)) < 6 and not TEST_KEY.match(value):
            problems.append(f'secrets/{name}: too weak or incomplete')
        elif name in ('auth_turnstile', 'smtp_password', 'auth_github_client', 'ai_provider_key') and len(value.split()) > 1:
            problems.append(f'secrets/{name}: must hold one value and nothing else')
    if TEST_KEY.match(content('auth_turnstile').decode(errors='replace')) and not local:
        problems.append('secrets/auth_turnstile: a published test secret lets every bot in')
    return problems


def main(arguments):
    if len(arguments) not in (2, 3) or arguments[2:] not in ([], ['--emit']):
        raise SystemExit(__doc__)
    if not Path(arguments[0]).is_file():
        raise SystemExit('The settings file does not exist. Run hosted.sh init')
    known = set(read_settings(TEMPLATE)[0])
    settings, problems = read_settings(arguments[0])
    problems += check_settings(settings, known) + check_secrets(settings, arguments[1])
    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1
    if arguments[2:]:
        # Every known name, so that a variable of the calling shell never decides.
        sys.stdout.write(''.join(f'{name}={settings.get(name, "")}\0' for name in sorted(known)))
    else:
        print(f'{len(known)} settings and the secret files: complete')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
