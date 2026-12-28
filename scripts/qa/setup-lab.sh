#!/usr/bin/env bash
# Prepare a private, offline-provider P1 fixture. Starting it is explicit.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd -P)
ref=${1:-HEAD}
[[ $# -le 2 && ${2:-} =~ ^(--up)?$ ]] || exit 2
sha=$(git rev-parse --verify --end-of-options "$ref^{commit}")
if [[ ${2:-} == --up ]]; then python3 "$here/preflight.py" gate; fi
base="$HOME/.local/state/devflow-qa/labs"
mkdir -p "$base"
root=$(mktemp -d "$base/dfqa-XXXXXXXX")
project=$(basename "$root" | tr '[:upper:]' '[:lower:]')
printf '%s\n' "$project" >"$root/.qa-lab"
printf 'Lab: %s\nRevision: %s\n' "$root" "$sha"
mkdir "$root/src"
git archive "$sha" | tar -x -C "$root/src"
cd "$root/src"
# These two bind mounts are read by non-owner container users. The lab root stays private.
chmod a+r scripts/split/provision.sh deploy/split/nginx-tls.conf
[[ -f scripts/split/auth_secrets.sh && ! -e .env && ! -e state ]] || exit 2
for f in api.py suite.py bulk.py gitflow.py probe.py mailtest.py ov.yml; do
  sed "s/qa-p1-replace-me/$project/g" "$here/history/p1/$f.txt" >"$f"
done
sed -e "s/qa-p1-replace-me/$project/g" -e '/^    stack build --quiet/i\    mkdir -p "$SPLIT_SECRETS/logs"; chmod 755 "$SPLIT_SECRETS/logs"' \
  "$here/history/p1/p1.sh.txt" >scripts/split/qa-local.sh
bash -n scripts/split/qa-local.sh
[[ ${2:-} == --up ]] || exit 0
python3 -c 'import requests'
# Drop caller secrets and Compose overrides before starting containers.
lab_env=(env -i "HOME=$HOME" "PATH=$PATH" "USER=${USER:-qa}" "JAVA_HOME=${JAVA_HOME:-}"
  "XDG_RUNTIME_DIR=${XDG_RUNTIME_DIR:-}" "COMPOSE_PROJECT_NAME=$project"
  DEVFLOW_AI_OFFLINE=true DEVFLOW_CHAT_WEBHOOKS=false DEVFLOW_GITHUB_LOGS=false)
("${lab_env[@]}" bash -c 'cd backend && ./gradlew --max-workers=2 :splitBootJars') >"$root/build.log" 2>&1
touch "$root/.started"
for phase in up seed; do
  "${lab_env[@]}" bash scripts/split/qa-local.sh "$phase" >"$root/$phase.log" 2>&1
done
echo 'Seeded local QA lab on https://devflow.localhost:28443'
