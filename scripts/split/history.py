"""Protect published SQL and enforce one global sequence, including pending work."""
import os
from pathlib import Path
import re
import subprocess


def check(old, current):
    for path, blob in old.items():
        if current.get(path) != blob:
            raise ValueError(f"Published migration changed: {path}")
    required = {'app', 'service-auth', 'service-board', 'service-gitci', 'service-ai', 'service-notification'}
    present = set()
    versions = []
    for path in current:
        parts = Path(path).parts
        if (len(parts) != 8 or parts[0] != 'backend' or parts[1] not in required
                or parts[2:-1] != ('src', 'main', 'resources', 'db', 'migration')):
            raise ValueError(f"Invalid migration location: {path}")
        present.add(parts[1])
        match = re.fullmatch(r'V([1-9]\d*)__\w+\.sql', Path(path).name)
        if not match:
            raise ValueError(f"Invalid versioned migration: {path}")
        versions.append(int(match[1]))
    if present != required:
        raise ValueError(f"Missing database baselines: {sorted(required - present)}")
    if sorted(versions) != list(range(1, len(current) + 1)):
        raise ValueError("Duplicate or missing migration version across databases")


def published(ref):
    paths = subprocess.check_output(['git', 'ls-tree', '-r', '--name-only', ref, 'backend'], text=True)
    return {p: subprocess.check_output(['git', 'show', f'{ref}:{p}'])
            for p in paths.splitlines() if '/src/main/resources/db/migration/' in p}


if __name__ == '__main__':
    base = os.getenv('BASE') or 'origin/develop'
    if not base.strip('0'):
        base = 'HEAD'
    pattern = 'backend/*/src/main/resources/db/migration/**/*'
    # main has no migration before the first release. They are published on develop then.
    old = published(base) or published('origin/develop')
    if not old:
        raise ValueError('No published comparison migrations')
    current = {str(p): p.read_bytes() for p in Path().glob(pattern) if p.is_file()}
    check(old, current)
