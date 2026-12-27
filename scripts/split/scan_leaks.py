"""Fail when a generated stack secret is visible in container metadata, images or logs."""
import os
from pathlib import Path
import subprocess
import sys


def secret_values(directory):
    """Map each secret to its file name. Configuration files keep the secret as the last word of a line."""
    values = {}
    for path in sorted(Path(directory).iterdir()):
        if not path.is_file():
            continue
        try:
            lines = path.read_text(encoding='ascii').splitlines()
        except UnicodeDecodeError:
            continue
        for line in lines:
            word = line.split()[-1] if line.split() else ''
            if len(word) >= 32:
                values[word] = path.name
    return values


def find_leaks(values, sources):
    """Name the secret and the source only. Never return the value itself."""
    return sorted({f'{name} in {source}' for source, text in sources.items()
                   for value, name in values.items() if value in text})


def run(*command):
    done = subprocess.run(command, text=True, capture_output=True, errors='replace')
    if done.returncode:
        raise RuntimeError(f'Cannot inspect the stack: {command[1]} {command[2]}')
    return done.stdout + done.stderr


def main():
    project = os.environ['COMPOSE_PROJECT_NAME']
    values = secret_values(os.environ['SPLIT_SECRETS'])
    if not values:
        raise RuntimeError('No secrets to compare')
    containers = run('docker', 'ps', '-aq', '--filter', f'label=com.docker.compose.project={project}').split()
    if not containers:
        raise RuntimeError('No containers to inspect')
    sources = {}
    images = set()
    for container in containers:
        name = run('docker', 'inspect', '-f', '{{.Name}}', container).strip()
        sources[f'{name} metadata'] = run('docker', 'inspect', container)
        sources[f'{name} logs'] = run('docker', 'logs', container)
        images.add(run('docker', 'inspect', '-f', '{{.Image}}', container).strip())
    for image in images:
        sources[f'{image[:19]} image'] = (run('docker', 'image', 'inspect', image)
                                          + run('docker', 'image', 'history', '--no-trunc', image))
    leaks = find_leaks(values, sources)
    if leaks:
        raise RuntimeError('Secret exposed: ' + ', '.join(leaks))
    print(f'No secret found across {len(containers)} containers and {len(images)} images')


if __name__ == '__main__':
    sys.exit(main())
