"""Coordinated backup, restore, queue reconciliation and operator replay for the split stack.

Talks to the stack only through `docker compose` (COMPOSE_PROJECT_NAME, COMPOSE_FILE, SPLIT_SECRETS).
Each owner database is read on its own; identifiers are compared here, never across databases.
"""
import argparse
import contextlib
import datetime
import fcntl
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
import uuid
import zlib

ROOT = Path(__file__).resolve().parents[2]
OWNERS = ('auth', 'board', 'gitci', 'ai', 'notification')
PRODUCERS = ('board', 'gitci', 'ai')
CONSUMERS = ('board', 'gitci', 'ai', 'notification')
APPS = ('gateway',) + OWNERS
RELEASED = ('web', *APPS, 'minio')
OBJECTS = 'attachments.tar'  # Only a public host has it, see Stack.hosted.
MEMBERS = {'manifest.json', OBJECTS} | {f'{owner}.dump' for owner in OWNERS}
OPERATOR = re.compile(r'[A-Za-z0-9._@-]{1,64}')
SET_FORMAT = 2
MAX_PUBLISH_ATTEMPTS = 5  # RabbitMqOutboxRelayWorker and GitCiOutboxRelayWorker
REASON = re.compile(r'[A-Za-z0-9 ._:,#()/-]{1,200}')
WEB_OVERLAY = 'compose.split.web.yml'
HOSTED_OVERLAY = 'compose.split.hosted.yml'
RECOVERY_LABEL = 'devflow-split-recovery'
DATABASE_CLIENT = ('exec', '-T', '-e', f'PGAPPNAME={RECOVERY_LABEL}', 'postgres')


class Refused(Exception):
    """A safety check failed. The message never contains key material, tokens or payloads."""


_signals = {'deferred': 0, 'received': None}


def handle_signals():
    """Turn a termination into an exception, so stopped services restart and plaintext is removed."""
    def stop(number, _):
        if _signals['deferred']:
            _signals['received'] = number
            return
        for name in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
            signal.signal(name, signal.SIG_IGN)
        raise SystemExit(128 + number)
    for name in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        signal.signal(name, stop)


@contextlib.contextmanager
def uninterrupted():
    """Finish cleanup before acting on a termination that arrives meanwhile."""
    _signals['deferred'] += 1
    try:
        yield
    finally:
        _signals['deferred'] -= 1
        received = _signals['received']
        if received and not _signals['deferred']:
            _signals['received'] = None
            raise SystemExit(128 + received)


@contextlib.contextmanager
def project_lock(project):
    """One recovery operation per Compose project on this host, from the first check to the end."""
    with open(Path('/tmp') / f'devflow-split-{project}.lock', 'a') as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refused(f'Another recovery operation is running for {project}') from None
        yield


def private_temp(stack):
    """Where a public host keeps plain dumps meanwhile: on its disk, because /tmp may be in memory. Call it under the lock."""
    folder = stack.secrets.parent / 'tmp'
    folder.mkdir(mode=0o700, exist_ok=True)
    folder.chmod(0o700)
    for leftover in folder.iterdir():  # A power cut or kill -9 leaves plain data behind.
        shutil.rmtree(leftover)
    tempfile.tempdir = str(folder)


def require_space(needs):
    """`needs` lists (directory, bytes). Directories of one file system share its free space."""
    total = {}
    for folder, size in needs:
        device = os.stat(folder).st_dev
        total[device] = (folder, total.get(device, (folder, 0))[1] + size)
    for folder, size in total.values():
        size += 64 << 20
        free = shutil.disk_usage(folder).free
        if free < size:
            raise Refused(f'{folder} has {free >> 20} MiB free but this needs about {size >> 20} MiB. Nothing was stopped or changed')


# ---- encrypted recovery set ----

def load_key(path):
    path = Path(path)
    if not path.is_file():
        raise Refused('Key file not found')
    if stat.S_IMODE(path.stat().st_mode) & 0o077:
        raise Refused('Key file must not be accessible to group or others (chmod 600)')
    lines = path.read_bytes().splitlines()
    key = lines[0] if lines else b''
    if len(key) < 32:
        raise Refused('Key file needs at least 32 characters on its first line')
    return key


def _mac(key, path):
    mac = hmac.new(hmac.digest(key, b'devflow-split-backup-mac-v1', 'sha256'), digestmod='sha256')
    with open(path, 'rb') as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b''):
            mac.update(chunk)
    return mac.hexdigest()


def _sha256(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b''):
            digest.update(chunk)
    return digest.hexdigest()


def _openssl(mode, key_path, source, target):
    # The passphrase is read from the file by openssl itself, so it never appears in arguments.
    result = subprocess.run(
        ['openssl', 'enc', mode, '-aes-256-ctr', '-pbkdf2', '-iter', '200000', '-md', 'sha256', '-salt',
         '-pass', f'file:{key_path}', '-in', str(source), '-out', str(target)], capture_output=True)
    if result.returncode:
        raise Refused('openssl could not process the recovery set')


def claim_set_directory(target):
    target = Path(target)
    try:
        target.mkdir(mode=0o700, parents=False)
    except FileExistsError:
        raise Refused(f'Recovery set already exists, refusing to overwrite: {target}') from None
    return target


def seal(manifest, files, key_path, target, claimed=False):
    """Write data.enc and data.hmac (encrypt-then-MAC) into a directory that did not exist before."""
    key = load_key(key_path)
    target = Path(target) if claimed else claim_set_directory(target)
    manifest = dict(manifest, files={name: _sha256(path) for name, path in files.items()})
    with tempfile.TemporaryDirectory() as temp:
        plain = Path(temp) / 'set.tar'
        document = Path(temp) / 'manifest.json'
        document.write_text(json.dumps(manifest, sort_keys=True, indent=1))
        with tarfile.open(plain, 'w') as archive:
            archive.add(document, 'manifest.json')
            for name, path in files.items():
                archive.add(path, name)
        _openssl('-e', key_path, plain, target / 'data.enc')
    (target / 'data.hmac').write_text(_mac(key, target / 'data.enc') + '\n')


def open_set(source, key_path, work):
    """Authenticate first, then decrypt into the private directory `work` and verify every file."""
    key = load_key(key_path)
    source, work = Path(source), Path(work)
    if not (source / 'data.enc').is_file() or not (source / 'data.hmac').is_file():
        raise Refused('Not a recovery set')
    if not hmac.compare_digest(_mac(key, source / 'data.enc').encode(), (source / 'data.hmac').read_bytes().strip()):
        raise Refused('Recovery set failed authentication: wrong key or modified archive')
    plain = work / 'set.tar'
    _openssl('-d', key_path, source / 'data.enc', plain)
    with tarfile.open(plain) as archive:
        members = archive.getmembers()
        if any(m.name not in MEMBERS or not m.isfile() for m in members):
            raise Refused('Unexpected entry in recovery set')
        for member in members:
            with archive.extractfile(member) as stream, open(work / member.name, 'wb') as out:
                shutil.copyfileobj(stream, out)
    plain.unlink()
    manifest = json.loads((work / 'manifest.json').read_text())
    for name, digest in manifest['files'].items():
        if name not in MEMBERS or not (work / name).is_file() or _sha256(work / name) != digest:
            raise Refused(f'Checksum mismatch: {name}')
    return manifest


# ---- migration history ----

def flyway_checksum(path):
    crc = 0
    text = Path(path).read_bytes().decode('utf-8-sig')
    for line in re.split('\r\n|\r|\n', text):
        crc = zlib.crc32(line.encode(), crc)
    return crc - (1 << 32) if crc >= 1 << 31 else crc


def check_history(databases, root=ROOT, allow_newer=False):
    """The backed up history must be exactly the migrations of this checkout.

    After a rollback the databases keep the migrations of the newer release, and the older services run on them, because
    Flyway ignores versions above its own. With allow_newer a set may hold them, or nobody could back up or upgrade again."""
    for owner in OWNERS:
        folder = Path(root) / f'backend/service-{owner}/src/main/resources/db/migration'
        expected = {path.name: (path.name.split('__')[0][1:], flyway_checksum(path)) for path in folder.glob('V*.sql')}
        rows = databases.get(owner, {}).get('history', [])
        if allow_newer and expected:
            last = max(int(version) for version, _ in expected.values())
            newer = [row['script'] for row in rows if row['success'] and int(row['version']) > last]
            if newer:
                print(f"{owner} keeps {len(newer)} migration(s) of a newer release: {' '.join(newer)}", flush=True)
            rows = [row for row in rows if row['script'] not in newer]
        actual = {row['script']: (row['version'], row['checksum']) for row in rows}
        if not expected or actual != expected or len(rows) != len(actual) or not all(r['success'] for r in rows):
            raise Refused(f'Migration history of {owner} does not match this checkout')


# ---- stack access ----

class Stack:
    def __init__(self):
        self.project = os.environ.get('COMPOSE_PROJECT_NAME', '')
        secrets = os.environ.get('SPLIT_SECRETS', '')
        if not re.fullmatch(r'[a-z0-9][a-z0-9_-]*', self.project) or not secrets:
            raise Refused('Set COMPOSE_PROJECT_NAME and SPLIT_SECRETS')
        self.secrets = Path(secrets).resolve()
        self.env = dict(os.environ, SPLIT_SECRETS=str(self.secrets))
        self.env.setdefault('COMPOSE_FILE', str(ROOT / 'compose.split.yml'))
        self.overlays = {Path(name).name for name in self.env['COMPOSE_FILE'].split(':')}
        # scripts/split/hosted.sh passes every file of the public host, so a set also covers the attachments.
        self.hosted = HOSTED_OVERLAY in self.overlays

    def compose(self, *args, data=None, stdin=None, stdout=subprocess.PIPE, check=True):
        # A new session keeps Ctrl-C away from docker, so only this process decides what stops.
        result = subprocess.run(['docker', 'compose', *args], cwd=ROOT, env=self.env, input=data, stdin=stdin,
                                stdout=stdout, stderr=subprocess.PIPE, start_new_session=True)
        if check and result.returncode and args[0] in ('exec', 'run'):
            # PostgreSQL quotes row values in its errors, so only the program and exit code are shown.
            program = next((arg for arg in args if arg in ('psql', 'pg_dump', 'pg_restore', 'rabbitmqctl',
                                                          'provision', 'sha256sum')), 'command')
            raise Refused(f'{program} failed with exit code {result.returncode}')
        if check and result.returncode:
            tail = result.stderr.decode(errors='replace').strip().splitlines()[-5:]
            raise Refused(f'docker compose {args[0]} failed: ' + ' | '.join(tail))
        return result

    def check_policy(self, allow_web=False):
        """Refuse overrides that point storage or secrets at anything outside this project."""
        rendered = self.compose('--profile', 'provision', 'config', '--format', 'json').stdout
        mode = ['--hosted'] if self.hosted else ['--web'] if allow_web and WEB_OVERLAY in self.overlays else []
        result = subprocess.run([sys.executable, str(ROOT / 'scripts/split/verify_stack.py'), *mode], env=self.env,
                                input=rendered, capture_output=True)
        if result.returncode:
            raise Refused('Compose configuration was not reviewed: '
                          + result.stderr.decode(errors='replace').strip().splitlines()[-1])

    def sql(self, owner, statement):
        database = 'postgres' if owner == 'postgres' else f'devflow_{owner}'
        return self.compose(*DATABASE_CLIENT, 'psql', '-X', '-q', '-U', 'postgres', '-d', database, '-At',
                            '-v', 'ON_ERROR_STOP=1', data=statement.encode()).stdout.decode().strip()

    def running(self):
        return self.compose('ps', '--services', '--status', 'running').stdout.decode().split()

    def containers(self, services):
        return self.compose('ps', '-q', *services).stdout.decode().split()

    def start_again(self, containers):
        """Start the same containers and wait until they are healthy.

        Compose would do more: `up` with the base file alone replaces the networks of a stack with overlays, and
        `start` needs the finished migration containers, which a prune removes."""
        # A new session keeps Ctrl-C away from docker, as in compose().
        started = subprocess.run(['docker', 'start', *containers], stdout=subprocess.DEVNULL, start_new_session=True)
        if started.returncode:
            raise Refused('Docker could not start every service again; start the stack by hand')
        deadline = time.monotonic() + 160
        while True:
            states = subprocess.check_output(
                ['docker', 'inspect', '--format', '{{.Name}} {{.State.Health.Status}}', *containers], text=True,
                start_new_session=True)
            waiting = [line.split()[0].lstrip('/') for line in states.splitlines() if not line.endswith(' healthy')]
            if not waiting:
                return
            if time.monotonic() > deadline:
                raise Refused('Not healthy after the backup: ' + ' '.join(waiting))
            time.sleep(1)

    def volume_tar(self, *args, **streams):
        """Read or fill the attachment volume in a one-shot container, while storage itself is stopped."""
        self.compose('run', '-T', '--rm', '--no-deps', '--label', f'{RECOVERY_LABEL}={self.project}',
                     '--entrypoint', 'tar', 'minio', '-C', '/data', *args, **streams)

    def project_resources(self):
        found = []
        for kind, listing in (('container', ['ps', '-a']), ('volume', ['volume', 'ls'])):
            output = subprocess.check_output(
                ['docker', *listing, '-q', '--filter', f'label=com.docker.compose.project={self.project}'], text=True)
            found += [f'{kind}:{item}' for item in output.split()]
        # A volume created by hand has this project's name but not its label.
        output = subprocess.check_output(['docker', 'volume', 'ls', '-q', '--filter', f'name=^{self.project}_'], text=True)
        return found + [f'volume:{item}' for item in output.split() if f'volume:{item}' not in found]

    def check_mounted_key(self, content):
        """The set is bound to this key, so the GitCI container must have started with it."""
        path = '/run/secrets/gitci_key'
        container = self.compose('ps', '-aq', 'gitci').stdout.decode().split()
        if not container:
            raise Refused('GitCI has no container, so its key cannot be checked')
        details = json.loads(subprocess.check_output(['docker', 'inspect', container[0]], text=True))[0]
        source = next((mount['Source'] for mount in details['Mounts'] if mount['Destination'] == path), None)
        started = datetime.datetime.fromisoformat(details['State']['StartedAt'][:19] + '+00:00').timestamp()
        host_file = self.secrets / 'gitci_key'
        same = (source is not None and Path(source).resolve() == host_file
                and f'SPLIT_GITCI_KEY_FILE={path}' in details['Config']['Env'])
        if same and details['State']['Running']:
            mounted = self.compose('exec', '-T', 'gitci', 'sha256sum', path).stdout.decode().split()[0]
            same = mounted == hashlib.sha256(content).hexdigest()
        if not same:
            raise Refused('GitCI does not use SPLIT_SECRETS/gitci_key')
        if host_file.stat().st_ctime >= started + 1:
            raise Refused('gitci_key changed after GitCI started; restart GitCI with the right key first')

    def set_login(self, allowed):
        """Shut the service and migration roles out of the cluster, or let them in again."""
        option = 'LOGIN' if allowed else 'NOLOGIN'
        self.sql('postgres', ' '.join(f'ALTER ROLE {owner}_{kind} {option};'
                                      for owner in OWNERS for kind in ('runtime', 'migration')))

    def settle(self):
        """End work an interrupted command left behind: docker keeps it running after its client is gone."""
        listing = ['docker', 'ps', '-q', '--filter', f'label={RECOVERY_LABEL}={self.project}']
        leftovers = subprocess.check_output(listing, text=True).split()
        if leftovers:
            subprocess.run(['docker', 'rm', '-f', *leftovers], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if 'postgres' in self.running():
            self.sql('postgres', "SELECT count(pg_terminate_backend(pid, 10000)) FROM pg_stat_activity "
                                 f"WHERE application_name = '{RECOVERY_LABEL}' AND pid <> pg_backend_pid();")
        if subprocess.check_output(listing, text=True).split():
            raise Refused('A recovery container is still running; remove it before the next command')


def require_empty_target(stack):
    if stack.project_resources():
        raise Refused('Restore target is not empty: the project already has containers or volumes')


def require_no_owner_databases(stack):
    if stack.sql('postgres', "SELECT string_agg(datname, ' ') FROM pg_database WHERE datname LIKE 'devflow%';"):
        raise Refused('Restore target already holds owner databases')


# ---- release of a public host ----

def checkout_commit():
    return subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()


def release_facts(stack):
    """The commit of this checkout and the images of the containers, which must be of the same release."""
    commit, images = checkout_commit(), {}
    containers = stack.compose('ps', '-aq', *RELEASED).stdout.decode().split()
    if containers:
        listing = subprocess.check_output(['docker', 'inspect', '--format', '{{.Config.Image}} {{.Image}}', *containers], text=True)
        images = dict(line.split() for line in listing.splitlines())
    other = sorted(name for name in images if not name.endswith(':' + commit[:12]))
    if other:
        raise Refused(f'These containers are not of the checked out release {commit[:12]}: ' + ' '.join(other))
    return {'commit': commit, 'images': images}


def check_release(manifest):
    """Another release may not know the events and the schema of the set, even when its migrations are the same."""
    release = manifest.get('release')
    if not release:
        raise Refused('The set does not name its commit, so it is not from a public host')
    if release['commit'] != checkout_commit():
        raise Refused(f"The set belongs to commit {release['commit']}. Check it out: git checkout --detach {release['commit']}")
    for name, image in release['images'].items():
        here = subprocess.run(['docker', 'image', 'inspect', '--format', '{{.Id}}', name], capture_output=True, text=True)
        if here.returncode:
            raise Refused(f'Image {name} is not on this machine')
        if here.stdout.strip() != image:
            print(f'NOTE: {name} is another build of the same commit than in the set', flush=True)


# ---- per-owner facts ----

HISTORY_SQL = """SELECT coalesce(json_agg(json_build_object('version', version, 'script', script,
    'checksum', checksum, 'success', success) ORDER BY installed_rank), '[]') FROM history.flyway_schema_history
    WHERE version IS NOT NULL;"""
COUNTS_SQL = r"""SELECT format('SELECT %L || ''|'' || count(*) FROM %I.%I', schemaname || '.' || tablename,
    schemaname, tablename) FROM pg_tables WHERE schemaname IN ('public', 'history') ORDER BY 1 \gexec
"""
# An order-independent checksum of every row, plus sequence positions and column definitions.
CONTENTS_SQL = r"""SELECT format('SELECT %L || ''|'' || coalesce(sum(hashtextextended(devflow_row::text, 0)::numeric), 0)
    FROM %I.%I devflow_row', schemaname || '.' || tablename, schemaname, tablename)
    FROM pg_tables WHERE schemaname IN ('public', 'history') ORDER BY 1 \gexec
SELECT schemaname || '.' || sequencename || '|' || coalesce(last_value::text, 'unused') FROM pg_sequences
    WHERE schemaname IN ('public', 'history') ORDER BY 1;
SELECT 'columns|' || md5(coalesce(string_agg(concat_ws(' ', a.attrelid::regclass, a.attname,
        format_type(a.atttypid, a.atttypmod), a.attnotnull, pg_get_expr(d.adbin, d.adrelid)), ','
        ORDER BY a.attrelid::regclass::text, a.attname), ''))
    FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
    LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
    WHERE n.nspname IN ('public', 'history') AND c.relkind IN ('r', 'p') AND a.attnum > 0 AND NOT a.attisdropped;
"""
ROLES = """(SELECT rolname::text AS r FROM pg_roles WHERE rolname ~ '_(runtime|migration)$'
    UNION SELECT 'public') roles"""
PRIVILEGES_SQL = f"""
SELECT concat_ws('|', 'db', r, has_database_privilege(r, current_database(), 'CONNECT'),
    has_database_privilege(r, current_database(), 'CREATE'), has_database_privilege(r, current_database(), 'TEMP'))
    FROM {ROLES};
SELECT concat_ws('|', 'schema', n.nspname, r, has_schema_privilege(r, n.oid, 'USAGE'),
    has_schema_privilege(r, n.oid, 'CREATE')) FROM pg_namespace n, {ROLES}
    WHERE n.nspname IN ('public', 'history');
-- Column privileges include the ones granted on the whole table.
SELECT concat_ws('|', 'table', n.nspname, c.relname, pg_get_userbyid(c.relowner), r,
    has_any_column_privilege(r, c.oid, 'SELECT'), has_any_column_privilege(r, c.oid, 'INSERT'),
    has_any_column_privilege(r, c.oid, 'UPDATE'), has_table_privilege(r, c.oid, 'DELETE'),
    has_table_privilege(r, c.oid, 'TRUNCATE'), has_any_column_privilege(r, c.oid, 'REFERENCES'),
    has_table_privilege(r, c.oid, 'TRIGGER'))
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace, {ROLES}
    WHERE n.nspname IN ('public', 'history') AND c.relkind IN ('r', 'p', 'v', 'm');
SELECT concat_ws('|', 'sequence', n.nspname, c.relname, pg_get_userbyid(c.relowner), r,
    has_sequence_privilege(r, c.oid, 'USAGE'), has_sequence_privilege(r, c.oid, 'SELECT'),
    has_sequence_privilege(r, c.oid, 'UPDATE'))
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace, {ROLES}
    WHERE n.nspname IN ('public', 'history') AND c.relkind = 'S';
SELECT concat_ws('|', 'function', p.oid::regprocedure, pg_get_userbyid(p.proowner), r,
    has_function_privilege(r, p.oid, 'EXECUTE')) FROM pg_proc p, {ROLES}
    WHERE p.pronamespace = 'public'::regnamespace
      AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e');
SELECT concat_ws('|', 'default', pg_get_userbyid(d.defaclrole), n.nspname, d.defaclobjtype, a::text)
    FROM pg_default_acl d JOIN pg_namespace n ON n.oid = d.defaclnamespace, unnest(d.defaclacl) a;
"""
# Column queried per owner to describe work that is still in flight.
INVENTORY = {
    'auth': {},
    'board': {'deliveries': "destination || ':' || status FROM split_transport_deliveries"},
    'gitci': {'deliveries': "destination || ':' || status FROM split_transport_deliveries",
              'gitOutbox': 'status FROM git_domain_event_outbox',
              'ciFailureOutbox': 'status FROM ci_failure_event_outbox',
              'ciTaskFailedIntents': 'status FROM split_ci_task_failed_intents',
              'logFetchJobs': 'status FROM ci_log_fetch_jobs',
              'clusterJobs': "status || CASE WHEN lease_until IS NULL THEN '' ELSE ':leased' END "
                             'FROM ci_failure_cluster_jobs'},
    'ai': {'deliveries': "destination || ':' || status FROM split_transport_deliveries",
           'summaryJobs': 'state FROM split_ai_ci_summary_jobs'},
    'notification': {},
}
for _owner in CONSUMERS:
    INVENTORY[_owner].update({
        'parked': 'consumer FROM split_transport_parked',
        'quarantined': 'consumer FROM split_transport_quarantine WHERE replayed_at IS NULL',
        'consumerRetries': 'consumer FROM split_transport_consumer_retries',
    })


def privileges(stack, owner):
    lines = sorted(stack.sql(owner, PRIVILEGES_SQL).splitlines())
    return lines, hashlib.sha256('\n'.join(lines).encode()).hexdigest()


def check_isolation(lines, owner):
    """Minimum restrictions, checked on their own: a source that already broke them must not be copied."""
    runtime, migration, connected = f'{owner}_runtime', f'{owner}_migration', set()
    for line in lines:
        kind, *fields = line.split('|')
        broken = False
        if kind == 'db':
            role, connect, create, temp = fields
            broken = 't' in (create, temp)
            if connect == 't':
                connected.add(role)
        elif kind == 'schema':
            schema, role, usage, create = fields
            broken = (create == 't' and role != migration) or (usage == 't' and role not in (runtime, migration))
        elif kind == 'table':
            schema, _, _, role, select, insert, update, delete, *administrative = fields
            if role == runtime:
                broken = 't' in administrative or (schema == 'history' and 't' in (insert, update, delete))
            elif role != migration:
                broken = 't' in (select, insert, update, delete, *administrative)
        elif kind == 'sequence':
            schema, _, _, role, usage, select, update = fields
            broken = role != migration and (update == 't' or (role != runtime and 't' in (usage, select)))
        if broken:
            raise Refused(f'Role isolation is broken on {owner}: {kind} {role}')
    if connected != {runtime, migration}:
        raise Refused(f'Role isolation is broken on {owner}: database access')


def facts(stack, owner):
    result = {'history': json.loads(stack.sql(owner, HISTORY_SQL)),
              'counts': dict(line.rsplit('|', 1) for line in stack.sql(owner, COUNTS_SQL).splitlines()),
              'contents': dict(line.rsplit('|', 1) for line in stack.sql(owner, CONTENTS_SQL).splitlines()),
              'inventory': {}}
    for name, source in INVENTORY[owner].items():
        column, table = source.split(' FROM ')
        result['inventory'][name] = json.loads(stack.sql(
            owner, f"SELECT coalesce(json_object_agg(k, n), '{{}}') FROM "
                   f"(SELECT {column} AS k, count(*) AS n FROM {table} GROUP BY 1) grouped;"))
    lines, result['privileges'] = privileges(stack, owner)
    check_isolation(lines, owner)
    return result


def object_facts(stack, archive):
    """Names, sizes and digests of the stored files, and the confirmed attachments that have none."""
    digest, keys, files = hashlib.sha256(), set(), 0
    with tarfile.open(archive) as entries:
        for entry in sorted(entries.getmembers(), key=lambda entry: entry.name):
            name = entry.name.removeprefix('./')
            if entry.isdir() or name.startswith('.minio.sys/'):
                continue
            if not entry.isfile():
                raise Refused('Unexpected entry in the attachment volume')
            content = hashlib.sha256()
            with entries.extractfile(entry) as stream:
                for chunk in iter(lambda: stream.read(1 << 20), b''):
                    content.update(chunk)
            digest.update(f'{name}|{entry.size}|{content.hexdigest()}\n'.encode())
            files += 1
            if name.endswith('/xl.meta'):  # MinIO keeps one directory per object.
                keys.add(name.removesuffix('/xl.meta').partition('/')[2])
    ready = stack.sql('board', "SELECT object_key FROM task_attachments WHERE status = 'READY';").splitlines()
    return {'present': True, 'objects': len(keys), 'files': files, 'sha256': digest.hexdigest(),
            'attachments_without_object': len(set(ready) - keys)}


def read_gitci_key(stack):
    """Read once, so the fingerprint, the digest and the checks are all about the same key."""
    return (Path(stack.secrets) / 'gitci_key').read_bytes()


def key_fingerprint(backup_key, content):
    return hmac.digest(backup_key, b'gitci_key:' + content.strip(), 'sha256').hex()


# ---- backup ----

def backup_size(stack):
    """An upper estimate: a dump is smaller than its database."""
    size = int(stack.sql('postgres', "SELECT coalesce(sum(pg_database_size(oid)), 0) FROM pg_database WHERE datname LIKE 'devflow%';"))
    if stack.hosted:
        size += int(stack.compose('run', '-T', '--rm', '--no-deps', '--label', f'{RECOVERY_LABEL}={stack.project}',
                                  '--entrypoint', 'du', 'minio', '-sk', '/data').stdout.split()[0]) << 10
    return size


def backup(stack, target, key_path, leave_stopped=False):
    key = load_key(key_path)
    destination, target, containers, fenced, complete = target, None, [], False, False
    try:
        with uninterrupted():
            target = claim_set_directory(destination)
        running = stack.running()
        if 'postgres' not in running:
            raise Refused('PostgreSQL must be running')
        gitci_key = read_gitci_key(stack)
        stack.check_mounted_key(gitci_key)
        release = release_facts(stack) if stack.hosted else None
        size = backup_size(stack)
        # The dumps and their archive are plain files, the encrypted set comes on top.
        require_space([(tempfile.gettempdir(), 2 * size), (target, size)])
        # A signed URL still works while Board is stopped, so storage and its public door stop too.
        services = (('web',) + APPS + ('minio',)) if stack.hosted else APPS
        stopped = [app for app in services if app in running]
        print('Quiescing: ' + (' '.join(stopped) or 'no application service is running'), flush=True)
        if stopped:
            containers = stack.containers(stopped)
            stack.compose('stop', *stopped)
        # From here on no service or migration can open a session, so nothing changes between the dumps.
        fenced = True
        stack.set_login(False)
        _require_no_sessions(stack)
        queues = None
        if 'rabbitmq' in running:
            listing = stack.compose('exec', '-T', 'rabbitmq', 'rabbitmqctl', '-q', 'list_queues', 'name',
                                    'messages', '--formatter', 'json').stdout
            queues = {row['name']: row['messages'] for row in json.loads(listing)}
        with tempfile.TemporaryDirectory() as temp:
            databases, files = {}, {}
            for owner in OWNERS:
                databases[owner] = facts(stack, owner)
                dump = Path(temp) / f'{owner}.dump'
                with open(dump, 'wb') as out:
                    stack.compose(*DATABASE_CLIENT, 'pg_dump', '-U', 'postgres', '-Fc',
                                  f'devflow_{owner}', stdout=out)
                files[dump.name] = dump
            # Only an administrator can still write; such a change must not end up in a sealed set.
            if any(databases[owner] != facts(stack, owner) for owner in OWNERS):
                raise Refused('The databases changed during the backup; no set was written')
            check_history(databases, allow_newer=stack.hosted)
            objects = {'present': False, 'note': 'Attachments are not in this set'}
            if stack.hosted:
                files[OBJECTS] = Path(temp) / OBJECTS
                with open(files[OBJECTS], 'wb') as out:
                    stack.volume_tar('-cf', '-', '.', stdout=out)
                objects = object_facts(stack, files[OBJECTS])
            manifest = {
                'format': SET_FORMAT, 'set_id': str(uuid.uuid4()),
                'created_at': datetime.datetime.now(datetime.timezone.utc).isoformat(),
                'compose_sha256': _sha256(ROOT / 'compose.split.yml'),
                'databases': databases,
                'broker': {'queues': queues, 'messages_archived': False,
                           'recovery': 'reconciliation from retained producer outboxes'},
                'object_store': objects,
                'off_host': {'verified': False},
                'excluded': ['stack secrets', 'signing keys', 'redis (ephemeral)', 'broker messages'],
                'gitci_key_fingerprint': key_fingerprint(key, gitci_key),
                'release': release,
            }
            if release:  # For people and hosted.sh. A restore trusts only the copy in the sealed manifest.
                (target / 'commit').write_text(release['commit'] + '\n')
            seal(manifest, files, key_path, target, claimed=True)  # Writes data.hmac last: with it the set is complete.
        complete = True
    except BaseException:
        with uninterrupted():
            if target:
                shutil.rmtree(target, ignore_errors=True)
            if fenced:
                stack.settle()
        raise
    finally:
        with uninterrupted():
            try:
                if fenced:
                    stack.set_login(True)
            finally:
                if containers and not (complete and leave_stopped):
                    stack.start_again(containers)
    print(f'Recovery set written: {target}')
    for owner, database in databases.items():
        print(f"  {owner}: {len(database['history'])} migrations, "
              f"{sum(map(int, database['counts'].values()))} rows, in flight {json.dumps(database['inventory'])}")
    print(f'  broker queues: {json.dumps(queues)}')
    print_objects(objects)
    hook = os.environ.get('SPLIT_BACKUP_OFFHOST_HOOK')
    if hook and subprocess.run([hook, str(target)]).returncode:
        raise Refused('Off-host hook failed; the local set is complete')
    print('OFF_HOST_COPY=unverified (' + ('hook ran, not verified here' if hook else 'no hook, local only') + ')')


def print_objects(objects):
    if objects['present']:
        print(f"  attachments: {objects['objects']} object(s), "
              f"{objects['attachments_without_object']} confirmed attachment(s) without one")
    else:
        print('  attachments: not in this set')


def _require_no_sessions(stack):
    for _ in range(30):
        if stack.sql('postgres', "SELECT count(*) FROM pg_stat_activity WHERE usename ~ '_(runtime|migration)$';") == '0':
            return
        time.sleep(1)
    raise Refused('A service or job still holds a database session')


# ---- reconciliation ----

def find_missing(confirmed, accounted):
    """Confirmed (producer, event, destination) rows with no receipt, quarantine or parked record."""
    missing = []
    for producer, rows in confirmed.items():
        for event_id, destination in rows:
            if destination not in CONSUMERS:
                raise Refused(f'Unknown destination in {producer} deliveries')
            if event_id not in accounted.get(destination, ()):
                missing.append((producer, event_id, destination))
    return sorted(missing)


def requeue_sql(producer, rows, operator, reason, run_id):
    """Make confirmed deliveries PENDING again. Event ID, scope and sequence rows are left untouched."""
    if producer not in PRODUCERS:
        raise Refused('Unknown producer')
    if not OPERATOR.fullmatch(operator) or not REASON.fullmatch(reason):
        raise Refused('Operator or reason contains unsupported characters')
    run_id = str(uuid.UUID(run_id))
    values = []
    for event_id, destination in rows:
        if destination not in CONSUMERS:
            raise Refused('Unknown destination')
        values.append(f"('{uuid.UUID(event_id)}'::uuid, '{destination}')")
    # The list is built before switching role because runtime roles have no TEMP privilege.
    statements = [
        'BEGIN;',
        'CREATE TEMP TABLE requeued (event_id uuid, destination text) ON COMMIT DROP;',
        f'GRANT SELECT ON requeued TO {producer}_runtime;',
        f"INSERT INTO requeued VALUES {', '.join(values)};",
        f'SET LOCAL ROLE {producer}_runtime;',
    ]
    statements.append(f"""WITH changed AS (
    UPDATE split_transport_deliveries d
    SET status = 'PENDING', attempt_count = 0, lease_owner = NULL, lease_expires_at = NULL,
        confirmed_at = NULL, last_error = 'RECONCILE_REQUEUED'
    FROM requeued r
    WHERE d.event_id = r.event_id AND d.destination = r.destination AND (d.status = 'CONFIRMED'
        OR d.status = 'PENDING' AND d.attempt_count >= {MAX_PUBLISH_ATTEMPTS})
    RETURNING d.event_id, d.destination)
INSERT INTO split_transport_replay_audit (consumer, event_id, operator_id, reason, correlation_id, outcome)
SELECT destination, event_id, '{operator}', '{reason}', '{run_id}', 'RECONCILE_REQUEUED' FROM changed;""")
    # A parent stays FAILED while another destination is quarantined, as in the live relays.
    ids = ("IN (SELECT r.event_id FROM requeued r WHERE NOT EXISTS (SELECT FROM split_transport_deliveries q "
           "WHERE q.event_id = r.event_id AND q.status = 'QUARANTINED'))")
    if producer == 'gitci':
        for table, key, lease in (('git_domain_event_outbox', 'id', ', claim_token = NULL, lease_until = NULL'),
                                  ('ci_failure_event_outbox', 'id', ', claim_token = NULL, lease_until = NULL'),
                                  ('split_ci_task_failed_intents', 'event_id', '')):
            statements.append(f"UPDATE {table} SET status = 'PENDING', published_at = NULL{lease} "
                              f"WHERE {key} {ids};")
    else:
        statements.append(f"UPDATE split_transport_outbox SET status = 'PENDING', completed_at = NULL "
                          f'WHERE event_id {ids};')
    statements.append('COMMIT;')
    return '\n'.join(statements)


def close_orphans_sql(rows, operator, reason, run_id):
    """GitCI deliveries whose source row was deleted. They cannot be published and would block the relay."""
    if not OPERATOR.fullmatch(operator) or not REASON.fullmatch(reason):
        raise Refused('Operator or reason contains unsupported characters')
    values = ', '.join(f"('{uuid.UUID(event_id)}'::uuid, '{destination}')" for event_id, destination in rows)
    return f"""BEGIN;
SET LOCAL ROLE gitci_runtime;
WITH changed AS (
    UPDATE split_transport_deliveries d
    SET status = 'QUARANTINED', last_error = 'SOURCE_DELETED', lease_owner = NULL, lease_expires_at = NULL
    FROM (VALUES {values}) orphan (event_id, destination)
    WHERE d.event_id = orphan.event_id AND d.destination = orphan.destination
    RETURNING d.event_id, d.destination)
INSERT INTO split_transport_replay_audit (consumer, event_id, operator_id, reason, correlation_id, outcome)
SELECT destination, event_id, '{operator}', '{reason}', '{uuid.UUID(run_id)}', 'RECONCILE_SOURCE_DELETED' FROM changed;
COMMIT;"""


def find_unsettled(stack):
    """Return (deliveries to publish again, GitCI deliveries whose source row no longer exists).

    Two source rows with the same ID make the relay pick one of them, so that is refused.
    A publisher that stopped during its last attempt leaves a PENDING row that the relay would only
    quarantine. It is published again with the same identity, and receipts suppress a duplicate."""
    confirmed, exhausted, orphans, accounted = {}, [], [], {}
    for producer in PRODUCERS:
        parents = (['git_domain_event_outbox p WHERE p.id', 'ci_failure_event_outbox p WHERE p.id',
                    'split_ci_task_failed_intents p WHERE p.event_id'] if producer == 'gitci'
                   else ['split_transport_outbox p WHERE p.event_id'])
        sources = ' + '.join(f'(SELECT count(*) FROM {parent} = d.event_id)' for parent in parents)
        output = stack.sql(producer, f"SELECT d.event_id, d.destination, d.status, {sources} "
                                     f"FROM split_transport_deliveries d WHERE d.status = 'CONFIRMED' "
                                     f"OR d.status = 'PENDING' AND (d.attempt_count >= {MAX_PUBLISH_ATTEMPTS} "
                                     f"OR {sources} <> 1);")
        confirmed[producer] = []
        for event_id, destination, status, parents_found in (line.split('|') for line in output.splitlines()):
            if int(parents_found) > 1:
                raise Refused(f'Ambiguous source rows for {producer} event {event_id}')
            if parents_found == '0':
                orphans.append((event_id, destination, status))
            elif status == 'PENDING':
                exhausted.append((producer, event_id, destination))
            else:
                confirmed[producer].append((event_id, destination))
    for consumer in CONSUMERS:
        query = ' UNION '.join(f"SELECT event_id FROM split_transport_{table} WHERE consumer = '{consumer}'"
                               for table in ('receipts', 'quarantine', 'parked'))
        accounted[consumer] = set(stack.sql(consumer, query + ';').split())
    orphans = [(event_id, destination) for event_id, destination, status in orphans
               if status == 'PENDING' or event_id not in accounted.get(destination, ())]
    return sorted(set(find_missing(confirmed, accounted)) | set(exhausted)), sorted(orphans)


def reconcile(stack, apply, operator, reason, accept_source_loss=False):
    if apply:
        busy = [app for app in APPS if app in stack.running()]
        if busy:
            raise Refused('Stop application services before applying: ' + ' '.join(busy))
    missing, orphans = find_unsettled(stack)
    print(f"RECONCILE {'apply' if apply else 'dry-run'}: {len(missing)} delivery(ies) published but never received")
    for producer, event_id, destination in missing:
        print(f'  {producer} -> {destination} {event_id}')
    if orphans:
        print(f'  {len(orphans)} GitCI delivery(ies) cannot be recovered: their source row was deleted')
        for event_id, destination in orphans:
            print(f'  gitci -> {destination} {event_id} SOURCE_DELETED')
        print('  Later events of the same task or pipeline stay parked at their consumer.')
        if apply and not accept_source_loss:
            raise Refused('Nothing was changed. Repeat with --accept-source-loss to give these deliveries up')
    if apply and (missing or orphans):
        run_id = str(uuid.uuid4())
        for producer in PRODUCERS:
            rows = [(event_id, destination) for owner, event_id, destination in missing if owner == producer]
            if rows:
                stack.sql(producer, requeue_sql(producer, rows, operator, reason, run_id))
        if orphans:
            stack.sql('gitci', close_orphans_sql(orphans, operator, reason, run_id))
        if find_unsettled(stack) != ([], []):
            raise Refused('Reconciliation did not converge')
        print(f'  requeued and audited, run {run_id}')
    return missing


# ---- restore ----

# The restore record is a comment on the maintenance database, which no owner dump touches.
RECORD = re.compile(r'devflow-split-restore:(pending|verified|reconciled|started):([0-9a-z-]+):([0-9a-f]+):([0-9a-f]+)')


def digest_of(databases):
    return hashlib.sha256(json.dumps(databases, sort_keys=True).encode()).hexdigest()


def state_digest(stack):
    return digest_of({owner: facts(stack, owner) for owner in OWNERS})


def save_record(stack, state, set_id, digest, key):
    record = f'devflow-split-restore:{state}:{set_id}:{digest}:{key}'
    if not RECORD.fullmatch(record):
        raise Refused('Invalid restore record')
    stack.sql('postgres', f"COMMENT ON DATABASE postgres IS '{record}';")
    note_stage(stack, state)


def note_stage(stack, stage):
    """Tell hosted.sh how far the restore is, also while PostgreSQL is down. It is written after the record, so it never runs ahead."""
    if stack.hosted:
        note = stack.secrets.parent / 'restoring-stage'
        fresh = note.with_suffix('.new')
        with open(fresh, 'w') as stream:
            stream.write(stage + '\n')
            stream.flush()
            os.fsync(stream.fileno())
        fresh.replace(note)


def reopen(stack):
    """Let the services in again after a backup that was killed. Call it under the lock, so no backup is running."""
    record = RECORD.fullmatch(stack.sql('postgres', "SELECT shobj_description(oid, 'pg_database') FROM pg_database "
                                                    "WHERE datname = 'postgres';"))
    if record and record[1] != 'started':
        raise Refused('This project holds a restore that is not complete')
    stack.settle()
    # A first deploy has no roles yet.
    locked = stack.sql('postgres', "SELECT rolname FROM pg_roles WHERE rolname ~ '_(runtime|migration)$' AND NOT rolcanlogin;").split()
    if set(locked) - {f'{owner}_{kind}' for owner in OWNERS for kind in ('runtime', 'migration')}:
        raise Refused('An unknown role may not log in')
    if locked:
        stack.sql('postgres', ' '.join(f'ALTER ROLE {role} LOGIN;' for role in locked))
        print('An earlier backup did not finish. The services may log in again', flush=True)


def resume(stack, operator, reason, accept_source_loss=False):
    """Reconcile while every producer and consumer is down, then start the whole stack once.

    Every attempt must find exactly the data the last completed step recorded."""
    record = RECORD.fullmatch(stack.sql('postgres', "SELECT shobj_description(oid, 'pg_database') FROM pg_database "
                                                    "WHERE datname = 'postgres';"))
    if not record or record[1] not in ('verified', 'reconciled'):
        raise Refused('No verified restore to resume in this project; restore the set into a new project')
    state, set_id, digest, key = record.groups()

    def check_key():
        if key != hashlib.sha256(read_gitci_key(stack)).hexdigest():
            raise Refused('SPLIT_SECRETS/gitci_key changed since the restore was verified')
    check_key()
    if digest != state_digest(stack):
        raise Refused('The databases changed since the restore was verified; restore the set into a new project')
    if state == 'verified':
        # Killed in here, the data may be neither the verified nor the reconciled ones, and no later attempt accepts them.
        note_stage(stack, 'reconciling')
        try:
            reconcile(stack, True, operator, reason, accept_source_loss)
        except Refused:
            if state_digest(stack) == digest:
                note_stage(stack, 'verified')
            raise
        digest = state_digest(stack)
        save_record(stack, 'reconciled', set_id, digest, key)
    check_key()
    # From here on services may write, so this restore can never be resumed again.
    save_record(stack, 'started', set_id, digest, key)
    print('Reconciliation passed; starting services', flush=True)
    try:
        stack.set_login(True)
        stack.compose('up', '-d', '--wait', '--wait-timeout', '160')
    except BaseException:
        with uninterrupted():
            stack.compose('stop', *APPS, 'rabbitmq', check=False)
            stack.set_login(False)
        # The data are complete. hosted.sh can start them, the demo has no command for that.
        print('Startup failed; services are stopped' + ('' if stack.hosted else '. Restore the set into a new project'), file=sys.stderr)
        raise


def restore(stack, source, key_path, hold, operator, reason, accept_source_loss=False):
    key = load_key(key_path)
    started = time.monotonic()
    archive = Path(source) / 'data.enc'
    if archive.is_file():
        # The archive with its files, later the files with the attachments read back.
        require_space([(tempfile.gettempdir(), 2 * archive.stat().st_size)])
    with tempfile.TemporaryDirectory() as temp:
        # Everything up to require_empty_target is read-only.
        manifest = open_set(source, key_path, temp)
        if manifest.get('format') != SET_FORMAT:
            raise Refused('Recovery set was written by another version of this tool')
        if stack.hosted:
            check_release(manifest)
        check_history(manifest['databases'], allow_newer=stack.hosted)
        gitci_key = read_gitci_key(stack)
        key_id = hashlib.sha256(gitci_key).hexdigest()
        if key_fingerprint(key, gitci_key) != manifest['gitci_key_fingerprint']:
            raise Refused('SPLIT_SECRETS/gitci_key differs from the backed up stack; stored secrets would be unreadable')
        require_empty_target(stack)
        objects = manifest['object_store']
        if objects['present'] and not stack.hosted:
            raise Refused('The set holds attachments; restore it with scripts/split/hosted.sh')
        print(f"Restoring set {manifest['set_id']} from {manifest['created_at']}", flush=True)
        if not stack.hosted:  # A public host only runs images of a release that is already loaded.
            stack.compose('build', '--quiet')
        stack.compose('up', '-d', '--no-deps', '--wait', 'postgres')
        require_no_owner_databases(stack)
        save_record(stack, 'pending', manifest['set_id'], '0', key_id)
        stack.compose('run', '-T', '--rm', '--no-deps', '--label', f'{RECOVERY_LABEL}={stack.project}', 'provision')
        stack.set_login(False)
        for owner in OWNERS:
            with open(Path(temp) / f'{owner}.dump', 'rb') as dump:
                stack.compose(*DATABASE_CLIENT, 'pg_restore', '-U', 'postgres', '-d', f'devflow_{owner}',
                              '--clean', '--if-exists', '--exit-on-error', '--single-transaction', stdin=dump)
        current = {owner: facts(stack, owner) for owner in OWNERS}
        for owner in OWNERS:
            expected, actual = manifest['databases'][owner], current[owner]
            for name in ('history', 'counts', 'contents', 'inventory', 'privileges'):
                if expected[name] != actual[name]:
                    raise Refused(f'Restored {name} of {owner} differs from the manifest; services stay down')
        if objects['present']:
            with open(Path(temp) / OBJECTS, 'rb') as archive:
                stack.volume_tar('-xf', '-', stdin=archive)
            with open(Path(temp) / 'restored.tar', 'wb') as out:
                stack.volume_tar('-cf', '-', '.', stdout=out)
            if object_facts(stack, Path(temp) / 'restored.tar') != objects:
                raise Refused('The restored attachments differ from the manifest; services stay down')
        save_record(stack, 'verified', manifest['set_id'], digest_of(current), key_id)
    print('Restored: history, per-table counts and contents, in-flight inventory and role privileges match the manifest')
    print_objects(objects)
    if hold:
        reconcile(stack, False, operator, reason)
        print('Held: no broker, consumer or relay is running. Continue with: restore.sh --resume')
    else:
        resume(stack, operator, reason, accept_source_loss)
    print(f'Restore step took {time.monotonic() - started:.0f}s')


# ---- operator replay ----

def operator_command(stack, service, command, operator, reason, token_file):
    """Run one audited decision in a one-shot container. The provisioned token never comes from the caller."""
    if not OPERATOR.fullmatch(operator) or not REASON.fullmatch(reason):
        raise Refused('Operator or reason contains unsupported characters')
    # Without a provisioned token the service itself refuses the attempt and audits it.
    provisioned = stack.secrets / 'replay_token'
    token = ('-v', f'{provisioned}:/run/secrets/replay_token:ro',
             '-e', 'SPLIT_OPERATOR_REPLAY_TOKEN_FILE=/run/secrets/replay_token') if provisioned.is_file() else ()
    with tempfile.TemporaryDirectory() as temp:
        # The container user must read the copy; the 0700 parent directory keeps it private on the host.
        presented = Path(temp) / 'token'
        presented.write_bytes(Path(token_file).read_bytes())
        presented.chmod(0o444)
        result = stack.compose(
            'run', '-T', '--rm', '--no-deps', '--label', f'{RECOVERY_LABEL}={stack.project}',
            *token, '-v', f'{presented}:/run/replay/operator_token:ro', service,
            *command, '--operator', operator, '--reason', reason,
            '--token-file', '/run/replay/operator_token', check=False)
    lines = [line for line in result.stdout.decode(errors='replace').splitlines()
             if line.startswith(('REPLAY ', 'CI_SUMMARY '))]
    print(lines[-1] if lines else f'{command[0]} command produced no result')
    return result.returncode


def replay(stack, service, event_id, operator, reason, token_file):
    return operator_command(stack, service, ('replay', '--event-id', str(uuid.UUID(event_id))),
                            operator, reason, token_file)


def ci_summaries(stack, args):
    if args.action == 'resolve':
        return operator_command(stack, 'ai', ('ci-summaries', 'resolve', '--attempt', str(uuid.UUID(args.attempt)),
                                              '--decision', args.decision), args.operator, args.reason, args.token_file)
    result = stack.compose('run', '-T', '--rm', '--no-deps', '--label', f'{RECOVERY_LABEL}={stack.project}', 'ai',
                           'ci-summaries', 'list', check=False)
    lines = [line for line in result.stdout.decode(errors='replace').splitlines() if line.startswith('CI_SUMMARY ')]
    print('\n'.join(lines) if lines else 'ci-summaries command produced no result')
    return result.returncode


def run(stack, args, parser):
    if args.command == 'backup':
        backup(stack, args.set_directory, args.key_file, args.leave_stopped)
    elif args.command == 'reopen':
        reopen(stack)
    elif args.command == 'reconcile':
        reconcile(stack, args.apply, args.operator, args.reason, args.accept_source_loss)
    elif args.command == 'replay':
        return replay(stack, args.service, args.event_id, args.operator, args.reason, args.token_file)
    elif args.command == 'ci-summaries':
        return ci_summaries(stack, args)
    elif args.resume:
        resume(stack, args.operator, args.reason, args.accept_source_loss)
    elif args.set_directory and args.key_file:
        restore(stack, args.set_directory, args.key_file, args.hold, args.operator, args.reason,
                args.accept_source_loss)
    else:
        parser.error('restore needs SET_DIRECTORY and --key-file, or --resume')
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(prog='recovery.py', description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest='command', required=True)
    sub = commands.add_parser('backup')
    sub.add_argument('set_directory')
    sub.add_argument('--key-file', required=True)
    sub.add_argument('--leave-stopped', action='store_true', help='for an upgrade: start nothing again after a success')
    sub = commands.add_parser('restore')
    sub.add_argument('set_directory', nargs='?')
    sub.add_argument('--key-file')
    sub.add_argument('--hold', action='store_true')
    sub.add_argument('--resume', action='store_true')
    commands.add_parser('reopen', help='let the services log in again after a backup that was killed')
    sub = commands.add_parser('reconcile')
    sub.add_argument('--apply', action='store_true')
    for name in ('restore', 'reconcile'):
        commands.choices[name].add_argument('--operator', default='recovery-operator')
        commands.choices[name].add_argument('--reason', default='broker recovery')
        commands.choices[name].add_argument('--accept-source-loss', action='store_true')
    sub = commands.add_parser('replay')
    sub.add_argument('service', choices=('gitci', 'ai', 'notification'))
    for name in ('--event-id', '--operator', '--reason', '--token-file'):
        sub.add_argument(name, required=True)
    actions = commands.add_parser('ci-summaries').add_subparsers(dest='action', required=True)
    actions.add_parser('list')
    sub = actions.add_parser('resolve')
    sub.add_argument('--decision', choices=('give-up', 'pay-again'), required=True)
    for name in ('--attempt', '--operator', '--reason', '--token-file'):
        sub.add_argument(name, required=True)
    args = parser.parse_args(argv)
    handle_signals()
    try:
        stack = Stack()
        with project_lock(stack.project):
            # Backup and restore do not know the data of the web overlay, so only operator commands accept it.
            stack.check_policy(allow_web=args.command in ('replay', 'ci-summaries'))
            if stack.hosted:
                private_temp(stack)
            try:
                return run(stack, args, parser)
            except Refused:
                raise
            except BaseException:
                with uninterrupted():
                    stack.settle()
                raise
    except Refused as refused:
        print(f'REFUSED: {refused}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
