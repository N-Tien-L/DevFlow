#!/usr/bin/env bash
set -euo pipefail
base="$HOME/.local/state/devflow-qa/labs"
[[ $# == 1 && -d "$1" && ! -L "$1" ]] || exit 2
root=$(cd "$1" && pwd -P)
[[ $(dirname "$root") == "$base" && $(basename "$root") =~ ^dfqa-[A-Za-z0-9]{8}$ ]] || exit 2
project=$(basename "$root" | tr '[:upper:]' '[:lower:]')
[[ -O "$root" && -f "$root/.qa-lab" && $(cat "$root/.qa-lab") == "$project" ]] || exit 2
if [[ -f "$root/.started" ]]; then
  cd "$root/src"
  env -i "PATH=$PATH" "HOME=$HOME" "XDG_RUNTIME_DIR=${XDG_RUNTIME_DIR:-}" \
    "SPLIT_SECRETS=$root/src/state/secrets" "COMPOSE_PROJECT_NAME=$project" \
    DEVFLOW_EDGE_HOST=devflow.localhost DEVFLOW_EDGE_PORT=28443 DEVFLOW_APPS_PREFIX=10.213.88 \
    DEVFLOW_SPLIT_TRUSTED_PROXIES='10\.213\.88\.10' GITCI_PUBLIC_BASE_URL=https://devflow.localhost:28443 \
    docker compose -p "$project" -f compose.split.yml -f compose.split.web.yml -f ov.yml --profile provision down -v
  cd "$base"
fi
rm -rf -- "$root"
