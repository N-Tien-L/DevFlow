#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
python3 -m unittest discover -s scripts/split
python3 scripts/split/history.py
# The optional monitoring overlay is reviewed here and started by nothing below.
SPLIT_SECRETS=/nonexistent docker compose -f compose.split.yml -f compose.split.web.yml -f compose.split.metrics.yml \
    --profile provision config --format json |
    SPLIT_SECRETS=/nonexistent python3 scripts/split/verify_stack.py --web --metrics
java_cmd=${JAVA_HOME:+$JAVA_HOME/bin/}java
if "$java_cmd" -version 2>&1 | grep -E 'version "21[."]' >/dev/null; then
    (cd backend && ./gradlew :splitBootJars :service-auth:test --console=plain)
    scripts/split/boundaries.sh
else
    echo "Using the repository JDK 21 container for split verification"
    docker compose -f docker-compose.test.yml run -T --rm backend-check bash -ec '
        ./gradlew :splitBootJars :service-auth:test --console=plain
        ../scripts/split/boundaries.sh
    '
fi
python3 scripts/split/artifacts.py
scripts/split/rehearse.sh
SPLIT_POSTGRES=pgvector/pgvector:pg17@sha256:5b07d56d9dff59b4dcfa6bb385f1870c9c4a2f30389bab4444e8d361e0739061 scripts/split/rehearse.sh
