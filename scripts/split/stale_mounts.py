"""Name the services whose mounted files changed after their container started. Reads container IDs from standard input."""
import datetime
import json
from pathlib import Path
import subprocess
import sys


def changed_at(path):
    """The last change of a file or of anything in a directory. ctime also sees a replaced file and a restored mtime."""
    path = Path(path)
    return max((entry.lstat().st_ctime for entry in (path, *(path.rglob('*') if path.is_dir() else ()))), default=0)


def seconds(stamp):
    """Docker writes nanoseconds, which older Python versions do not read."""
    whole, _, fraction = stamp.rstrip('Z').partition('.')
    return datetime.datetime.fromisoformat(whole + '+00:00').timestamp() + float('0.' + (fraction or '0'))


def stale(containers, changed=changed_at):
    found = []
    for container in containers:
        started = seconds(container['State']['StartedAt'])
        for mount in container['Mounts']:
            try:
                if mount['Type'] == 'bind' and changed(mount['Source']) > started:
                    found.append(container['Config']['Labels']['com.docker.compose.service'])
                    break
            except FileNotFoundError:  # Compose names the missing file better.
                continue
    return found


if __name__ == '__main__':
    ids = sys.stdin.read().split()
    print(*stale(json.loads(subprocess.check_output(['docker', 'inspect', *ids]))) if ids else ())
