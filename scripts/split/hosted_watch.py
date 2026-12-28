"""Watch a public host and stop with an error when a stop condition of the T-085 design, section 8, holds.

Unhealthy for more than 2 minutes, more than 1 % of the answers 5xx over 5 minutes, or p95 above 1 s for 10 minutes.
It reads container states and the access log of web. scripts/split/hosted.sh watch MINUTES starts it.
"""
import ipaddress
import json
import re
import subprocess
import sys
import time

ENTRY = re.compile(r'(\S+) \[[^]]*\] "(\S+) (\S+) [^"]*" (\d{3}) \d+ ([0-9.]+) ')
# Streams stay open on purpose, and a model may think for a minute.
SLOW = re.compile(r'/ws$|/sse$|/mcp/|/api/v1/ai/')
FEW = 20  # One error among few requests says nothing about a rate.


def requests(log):
    """(status, seconds) of each request. The inner hop of a file request is written by 127.0.0.1 and counts once."""
    found = [match.groups() for match in map(ENTRY.search, log.splitlines()) if match]
    return [(int(status), None if SLOW.search(path) else float(seconds))
            for address, _, path, status, seconds in found if address != '127.0.0.1']


def visitors(log):
    """Addresses of visitors, and whether all of them are private. Then Docker or a proxy hides who is there."""
    found = {match[1] for match in map(ENTRY.search, log.splitlines()) if match and match[1] != '127.0.0.1'}
    return len(found), bool(found) and all(ipaddress.ip_address(address).is_private for address in found)


def error_rate(entries):
    return sum(status >= 500 for status, _ in entries) / len(entries) if len(entries) >= FEW else 0


def p95(entries):
    times = sorted(seconds for _, seconds in entries if seconds is not None)
    return times[int(len(times) * 0.95)] if len(times) >= FEW else 0


def unhealthy(states):
    return sorted(state['Service'] for state in states
                  if state['State'] != 'running' and not state['Service'].startswith(('migrate-', 'provision'))
                  or state['State'] == 'running' and state.get('Health') not in ('healthy', ''))


def compose(*args):
    return subprocess.run(['docker', 'compose', *args], capture_output=True, text=True, check=True).stdout


def main(minutes):
    end, bad_since, slow_since = time.monotonic() + 60 * minutes, None, None
    while True:
        now = time.monotonic()
        bad = unhealthy([json.loads(line) for line in compose('ps', '-a', '--format', 'json').splitlines()])
        log = compose('logs', '--no-log-prefix', '--since', '5m', 'web')
        recent, (addresses, hidden) = requests(log), visitors(log)
        rate, slowest = error_rate(recent), p95(recent)
        bad_since = (bad_since or now) if bad else None
        slow_since = (slow_since or now) if slowest > 1 else None
        print(f"{time.strftime('%T')} {len(recent)} requests from {addresses} address(es) in 5 min, 5xx {rate:.1%}, p95 {slowest:.2f} s, "
              f"unhealthy: {' '.join(bad) or 'none'}", flush=True)
        if hidden:
            print('WARNING: every address is private, so all visitors share one limit', file=sys.stderr)
        for broken, reason in ((bad_since and now - bad_since > 120, 'unhealthy for more than 2 minutes'),
                               (rate > 0.01, 'more than 1 % of the answers are 5xx'),
                               (slow_since and now - slow_since > 600, 'p95 above 1 s for 10 minutes')):
            if broken:
                print(f'STOP: {reason}. Close the app or roll back, see DEPLOY_SPLIT.md', file=sys.stderr)
                return 1
        if now >= end:
            print('No stop condition was met')
            return 0
        time.sleep(min(30, max(1, end - now)))


if __name__ == '__main__':
    sys.exit(main(float(sys.argv[1])))
