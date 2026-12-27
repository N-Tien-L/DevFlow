"""Coordinated backup, restore, queue reconciliation and operator replay for the split stack.

Talks to the stack only through `docker compose` (COMPOSE_PROJECT_NAME, COMPOSE_FILE, SPLIT_SECRETS).
Each owner database is read on its own; identifiers are compared here, never across databases.
"""
import argparse
import datetime
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shutil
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
CONSUMERS = ('board', 'ai', 'notification')
APPS = ('gateway',) + OWNERS
MEMBERS = {'manifest.json'} | {f'{owner}.dump' for owner in OWNERS}
OPERATOR = re.compile(r'[A-Za-z0-9._@-]{1,64}')
REASON = re.compile(r'[A-Za-z0-9 ._:,#()/-]{1,200}')


class Refused(Exception):
    """A safety check failed. The message never contains key material, tokens or payloads."""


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


def check_history(databases, root=ROOT):
    """The backed up history must be exactly the migrations of this checkout."""
    for owner in OWNERS:
        folder = Path(root) / f'backend/service-{owner}/src/main/resources/db/migration'
        expected = {path.name: (path.name.split('__')[0][1:], flyway_checksum(path)) for path in folder.glob('V*.sql')}
        rows = databases.get(owner, {}).get('history', [])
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

    def compose(self, *args, data=None, stdin=None, stdout=subprocess.PIPE, check=True):
        result = subprocess.run(['docker', 'compose', *args], cwd=ROOT, env=self.env, input=data, stdin=stdin,
                                stdout=stdout, stderr=subprocess.PIPE)
        if check and result.returncode:
            tail = result.stderr.decode(errors='replace').strip().splitlines()[-5:]
            raise Refused(f'docker compose {args[0]} failed: ' + ' | '.join(tail))
        return result

    def sql(self, owner, statement):
        database = 'postgres' if owner == 'postgres' else f'devflow_{owner}'
        return self.compose('exec', '-T', 'postgres', 'psql', '-X', '-q', '-U', 'postgres', '-d', database, '-At',
                            '-v', 'ON_ERROR_STOP=1', data=statement.encode()).stdout.decode().strip()

    def running(self):
        return self.compose('ps', '--services', '--status', 'running').stdout.decode().split()

    def project_resources(self):
        found = []
        for kind, listing in (('container', ['ps', '-a']), ('volume', ['volume', 'ls'])):
            output = subprocess.check_output(
                ['docker', *listing, '-q', '--filter', f'label=com.docker.compose.project={self.project}'], text=True)
            found += [f'{kind}:{item}' for item in output.split()]
        return found


def require_empty_target(stack):
    if stack.project_resources():
        raise Refused('Restore target is not empty: the project already has containers or volumes')


# ---- per-owner facts ----

HISTORY_SQL = """SELECT coalesce(json_agg(json_build_object('version', version, 'script', script,
    'checksum', checksum, 'success', success) ORDER BY installed_rank), '[]') FROM history.flyway_schema_history
    WHERE version IS NOT NULL;"""
COUNTS_SQL = r"""SELECT format('SELECT %L || ''|'' || count(*) FROM %I.%I', schemaname || '.' || tablename,
    schemaname, tablename) FROM pg_tables WHERE schemaname IN ('public', 'history') ORDER BY 1 \gexec
"""
ROLES = """(SELECT rolname::text AS r FROM pg_roles WHERE rolname ~ '_(runtime|migration)$'
    UNION SELECT 'public') roles"""
PRIVILEGES_SQL = f"""
SELECT concat_ws('|', 'db', r, has_database_privilege(r, current_database(), 'CONNECT')) FROM {ROLES};
SELECT concat_ws('|', 'schema', n.nspname, r, has_schema_privilege(r, n.oid, 'USAGE'),
    has_schema_privilege(r, n.oid, 'CREATE')) FROM pg_namespace n, {ROLES}
    WHERE n.nspname IN ('public', 'history');
SELECT concat_ws('|', 'table', n.nspname, c.relname, pg_get_userbyid(c.relowner), r,
    has_table_privilege(r, c.oid, 'SELECT'), has_table_privilege(r, c.oid, 'INSERT'),
    has_table_privilege(r, c.oid, 'UPDATE'), has_table_privilege(r, c.oid, 'DELETE'),
    has_table_privilege(r, c.oid, 'TRUNCATE'), has_table_privilege(r, c.oid, 'REFERENCES'),
    has_table_privilege(r, c.oid, 'TRIGGER'))
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace, {ROLES}
    WHERE n.nspname IN ('public', 'history') AND c.relkind IN ('r', 'p', 'v', 'm');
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
              'logFetchJobs': 'status FROM ci_log_fetch_jobs'},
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
    connect = {line.split('|')[1] for line in lines if line.startswith('db|') and line.endswith('|t')}
    if connect != {f'{owner}_runtime', f'{owner}_migration'}:
        raise Refused(f'Role isolation is broken on {owner}')


def facts(stack, owner):
    result = {'history': json.loads(stack.sql(owner, HISTORY_SQL)),
              'counts': dict(line.rsplit('|', 1) for line in stack.sql(owner, COUNTS_SQL).splitlines()),
              'inventory': {}}
    for name, source in INVENTORY[owner].items():
        column, table = source.split(' FROM ')
        result['inventory'][name] = json.loads(stack.sql(
            owner, f"SELECT coalesce(json_object_agg(k, n), '{{}}') FROM "
                   f"(SELECT {column} AS k, count(*) AS n FROM {table} GROUP BY 1) grouped;"))
    lines, result['privileges'] = privileges(stack, owner)
    check_isolation(lines, owner)
    return result


def key_fingerprint(backup_key, secrets):
    content = (Path(secrets) / 'gitci_key').read_bytes().strip()
    return hmac.digest(backup_key, b'gitci_key:' + content, 'sha256').hex()


# ---- backup ----

def backup(stack, target, key_path):
    key = load_key(key_path)
    target = claim_set_directory(target)
    stopped = []
    try:
        running = stack.running()
        if 'postgres' not in running:
            raise Refused('PostgreSQL must be running')
        stopped = [app for app in APPS if app in running]
        print('Quiescing: ' + (' '.join(stopped) or 'no application service is running'), flush=True)
        if stopped:
            stack.compose('stop', *stopped)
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
                    stack.compose('exec', '-T', 'postgres', 'pg_dump', '-U', 'postgres', '-Fc',
                                  f'devflow_{owner}', stdout=out)
                files[dump.name] = dump
            check_history(databases)
            manifest = {
                'format': 1, 'set_id': str(uuid.uuid4()),
                'created_at': datetime.datetime.now(datetime.timezone.utc).isoformat(),
                'compose_sha256': _sha256(ROOT / 'compose.split.yml'),
                'databases': databases,
                'broker': {'queues': queues, 'messages_archived': False,
                           'recovery': 'reconciliation from retained producer outboxes'},
                'object_store': {'present': False, 'note': 'The split stack has no object store'},
                'off_host': {'verified': False},
                'excluded': ['stack secrets', 'signing keys', 'redis (ephemeral)', 'broker messages'],
                'gitci_key_fingerprint': key_fingerprint(key, stack.secrets),
            }
            seal(manifest, files, key_path, target, claimed=True)
    except BaseException:
        shutil.rmtree(target, ignore_errors=True)
        raise
    finally:
        if stopped:
            stack.compose('up', '-d', '--no-deps', '--no-recreate', '--wait', '--wait-timeout', '160', *stopped)
    print(f'Recovery set written: {target}')
    for owner, database in databases.items():
        print(f"  {owner}: {len(database['history'])} migrations, "
              f"{sum(map(int, database['counts'].values()))} rows, in flight {json.dumps(database['inventory'])}")
    print(f'  broker queues: {json.dumps(queues)}')
    hook = os.environ.get('SPLIT_BACKUP_OFFHOST_HOOK')
    if hook and subprocess.run([hook, str(target)]).returncode:
        raise Refused('Off-host hook failed; the local set is complete')
    print('OFF_HOST_COPY=unverified (' + ('hook ran, not verified here' if hook else 'no hook, local only') + ')')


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
    WHERE d.event_id = r.event_id AND d.destination = r.destination AND d.status = 'CONFIRMED'
    RETURNING d.event_id, d.destination)
INSERT INTO split_transport_replay_audit (consumer, event_id, operator_id, reason, correlation_id, outcome)
SELECT destination, event_id, '{operator}', '{reason}', '{run_id}', 'RECONCILE_REQUEUED' FROM changed;""")
    ids = 'IN (SELECT event_id FROM requeued)'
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


def _missing(stack):
    confirmed, accounted = {}, {}
    for producer in PRODUCERS:
        output = stack.sql(producer, "SELECT event_id, destination FROM split_transport_deliveries "
                                     "WHERE status = 'CONFIRMED';")
        confirmed[producer] = [tuple(line.split('|')) for line in output.splitlines()]
    for consumer in CONSUMERS:
        query = ' UNION '.join(f"SELECT event_id FROM split_transport_{table} WHERE consumer = '{consumer}'"
                               for table in ('receipts', 'quarantine', 'parked'))
        accounted[consumer] = set(stack.sql(consumer, query + ';').split())
    return find_missing(confirmed, accounted)


def reconcile(stack, apply, operator, reason):
    if apply:
        busy = [app for app in APPS if app in stack.running()]
        if busy:
            raise Refused('Stop application services before applying: ' + ' '.join(busy))
    missing = _missing(stack)
    print(f"RECONCILE {'apply' if apply else 'dry-run'}: {len(missing)} delivery(ies) confirmed but never received")
    for producer, event_id, destination in missing:
        print(f'  {producer} -> {destination} {event_id}')
    if apply and missing:
        run_id = str(uuid.uuid4())
        for producer in PRODUCERS:
            rows = [(event_id, destination) for owner, event_id, destination in missing if owner == producer]
            if rows:
                stack.sql(producer, requeue_sql(producer, rows, operator, reason, run_id))
        if _missing(stack):
            raise Refused('Reconciliation did not converge')
        print(f'  requeued and audited, run {run_id}')
    return missing


# ---- restore ----

# Stored as a comment on the maintenance database, which no owner dump touches.
RESTORE_PENDING = 'devflow-split-restore:pending'
RESTORE_VERIFIED = 'devflow-split-restore:verified'


def mark_restore(stack, state):
    stack.sql('postgres', f"COMMENT ON DATABASE postgres IS '{state}';")


def resume(stack, operator, reason):
    """Reconcile while every producer and consumer is down, then start the whole stack."""
    state = stack.sql('postgres', "SELECT shobj_description(oid, 'pg_database') FROM pg_database "
                                  "WHERE datname = 'postgres';")
    if state != RESTORE_VERIFIED:
        raise Refused('No verified restore in this project; restore the set into a new project')
    reconcile(stack, True, operator, reason)
    print('Reconciliation passed; starting services', flush=True)
    stack.compose('up', '-d', '--wait', '--wait-timeout', '160')


def restore(stack, source, key_path, hold, operator, reason):
    key = load_key(key_path)
    started = time.monotonic()
    with tempfile.TemporaryDirectory() as temp:
        # Everything up to require_empty_target is read-only.
        manifest = open_set(source, key_path, temp)
        check_history(manifest['databases'])
        if key_fingerprint(key, stack.secrets) != manifest['gitci_key_fingerprint']:
            raise Refused('SPLIT_SECRETS/gitci_key differs from the backed up stack; stored secrets would be unreadable')
        require_empty_target(stack)
        print(f"Restoring set {manifest['set_id']} from {manifest['created_at']}", flush=True)
        stack.compose('build', '--quiet')
        stack.compose('up', '-d', '--wait', 'postgres')
        mark_restore(stack, RESTORE_PENDING)
        stack.compose('run', '-T', '--rm', '--no-deps', 'provision')
        for owner in OWNERS:
            with open(Path(temp) / f'{owner}.dump', 'rb') as dump:
                stack.compose('exec', '-T', 'postgres', 'pg_restore', '-U', 'postgres', '-d', f'devflow_{owner}',
                              '--clean', '--if-exists', '--exit-on-error', '--single-transaction', stdin=dump)
        for owner in OWNERS:
            expected, actual = manifest['databases'][owner], facts(stack, owner)
            for name in ('history', 'counts', 'inventory', 'privileges'):
                if expected[name] != actual[name]:
                    raise Refused(f'Restored {name} of {owner} differs from the manifest; services stay down')
        mark_restore(stack, RESTORE_VERIFIED)
    print('Restored: history, per-table counts, in-flight inventory and role privileges match the manifest')
    if hold:
        reconcile(stack, False, operator, reason)
        print('Held: no broker, consumer or relay is running. Continue with: restore.sh --resume')
    else:
        resume(stack, operator, reason)
    print(f'Restore step took {time.monotonic() - started:.0f}s')


# ---- operator replay ----

def replay(stack, service, event_id, operator, reason, token_file):
    if not OPERATOR.fullmatch(operator) or not REASON.fullmatch(reason):
        raise Refused('Operator or reason contains unsupported characters')
    provisioned = stack.secrets / 'replay_token'
    if not provisioned.is_file():
        raise Refused('No operator token is provisioned: create SPLIT_SECRETS/replay_token')
    with tempfile.TemporaryDirectory() as temp:
        # The container user must read the copy; the 0700 parent directory keeps it private on the host.
        presented = Path(temp) / 'token'
        presented.write_bytes(Path(token_file).read_bytes())
        presented.chmod(0o444)
        result = stack.compose(
            'run', '-T', '--rm', '--no-deps',
            '-v', f'{provisioned}:/run/secrets/replay_token:ro', '-v', f'{presented}:/run/replay/operator_token:ro',
            '-e', 'SPLIT_OPERATOR_REPLAY_TOKEN_FILE=/run/secrets/replay_token', service,
            'replay', '--event-id', str(uuid.UUID(event_id)), '--operator', operator, '--reason', reason,
            '--token-file', '/run/replay/operator_token', check=False)
    lines = [line for line in result.stdout.decode(errors='replace').splitlines() if line.startswith('REPLAY ')]
    print(lines[-1] if lines else 'Replay command produced no result')
    return result.returncode


def main(argv=None):
    parser = argparse.ArgumentParser(prog='recovery.py', description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest='command', required=True)
    sub = commands.add_parser('backup')
    sub.add_argument('set_directory')
    sub.add_argument('--key-file', required=True)
    sub = commands.add_parser('restore')
    sub.add_argument('set_directory', nargs='?')
    sub.add_argument('--key-file')
    sub.add_argument('--hold', action='store_true')
    sub.add_argument('--resume', action='store_true')
    sub = commands.add_parser('reconcile')
    sub.add_argument('--apply', action='store_true')
    for name in ('restore', 'reconcile'):
        commands.choices[name].add_argument('--operator', default='recovery-operator')
        commands.choices[name].add_argument('--reason', default='broker recovery')
    sub = commands.add_parser('replay')
    sub.add_argument('service', choices=('ai', 'notification'))
    for name in ('--event-id', '--operator', '--reason', '--token-file'):
        sub.add_argument(name, required=True)
    args = parser.parse_args(argv)
    try:
        stack = Stack()
        if args.command == 'backup':
            backup(stack, args.set_directory, args.key_file)
        elif args.command == 'reconcile':
            reconcile(stack, args.apply, args.operator, args.reason)
        elif args.command == 'replay':
            return replay(stack, args.service, args.event_id, args.operator, args.reason, args.token_file)
        elif args.resume:
            resume(stack, args.operator, args.reason)
        elif args.set_directory and args.key_file:
            restore(stack, args.set_directory, args.key_file, args.hold, args.operator, args.reason)
        else:
            parser.error('restore needs SET_DIRECTORY and --key-file, or --resume')
    except Refused as refused:
        print(f'REFUSED: {refused}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
