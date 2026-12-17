#!/usr/bin/env bash
# Read-only smoke checks for the local DevFlow workstation.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
context-mode doctor --agents codex,opencode
servers=$(opencode2 mcp list)
printf '%s\n' "$servers"
for server in context-mode context7; do
    grep -Eq "$server[[:space:]]+connected" <<< "$servers"
done
agy mcp list | grep -E 'context-mode.*enabled'
plugins=$(agy plugin list)
for plugin in rtk context7; do
    grep -F -- "- $plugin (enabled" <<< "$plugins"
done
python3 - <<'PY'
import json
import os
import subprocess
import tomllib
from pathlib import Path

home = Path.home()
for base in {home/'.codex', Path(os.environ.get('CODEX_HOME', home/'.codex'))}:
    config = tomllib.loads((base/'config.toml').read_text())
    hooks = (base/'hooks.json').read_text()
    if not {'context-mode','context7'} <= config['mcp_servers'].keys() or not all(
            token in hooks for token in ('rtk hook codex','context-mode')):
        raise SystemExit(f'Incomplete integrations in {base}')
for agent, payload in {
    'codex': json.dumps(dict(permission_mode='default', hook_event_name='PreToolUse',
                            tool_name='Bash', tool_input=dict(command='git status'))),
    'antigravity': json.dumps(dict(toolCall=dict(name='run_command', args=dict(CommandLine='git status')))),
    'opencode': None,
}.items():
    command = ['rtk','hook',agent] + (['git status'] if payload is None else [])
    result = subprocess.check_output(command, input=payload, text=True)
    if 'rtk git status' not in result:
        raise SystemExit(f'RTK rewrite failed for {agent}')
    print(f'{agent} RTK rewrite PASS')
PY
"$HOME/.local/share/devflow-search-venv/bin/python" scripts/agents/search.py --benchmark
