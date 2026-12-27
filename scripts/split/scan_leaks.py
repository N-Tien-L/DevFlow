"""Fail when a generated stack secret is visible in container metadata, images or logs.

With --redact, copy standard input to standard output without those secrets.
"""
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


def redact(values, source, target):
    for line in source:
        for value, name in values.items():
            line = line.replace(value, f'[REDACTED:{name}]')
        target.write(line)
        target.flush()


def source_label(values, service, container):
    """Prefer the service name. Use the container ID when the name itself holds a secret."""
    return container[:12] if not service or any(value in service for value in values) else service


def run(*command):
    done = subprocess.run(command, text=True, capture_output=True, errors='replace')
    if done.returncode:
        raise RuntimeError(f'Cannot inspect the stack: {command[1]} {command[2]}')
    return done.stdout + done.stderr


def main():
    values = secret_values(os.environ['SPLIT_SECRETS'])
    if not values:
        raise RuntimeError('No secrets to compare')
    if sys.argv[1:] == ['--redact']:
        sys.stdin.reconfigure(errors='replace')
        redact(values, sys.stdin, sys.stdout)
        return
    project = os.environ['COMPOSE_PROJECT_NAME']
    containers = run('docker', 'ps', '-aq', '--filter', f'label=com.docker.compose.project={project}').split()
    if not containers:
        raise RuntimeError('No containers to inspect')
    sources = {}
    images = set()
    for container in containers:
        service = run('docker', 'inspect', '-f', '{{index .Config.Labels "com.docker.compose.service"}}', container)
        name = source_label(values, service.strip(), container)
        sources[f'{name} metadata'] = sources.get(f'{name} metadata', '') + run('docker', 'inspect', container)
        sources[f'{name} logs'] = sources.get(f'{name} logs', '') + run('docker', 'logs', container)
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
