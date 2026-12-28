#!/usr/bin/env bash
# Without an argument, runs every stage in order. CI runs each stage on its own runner.
set -euo pipefail
cd "$(dirname "$0")/../.."
stage=${1:-all}
case "$stage" in
    all|static|rehearse|rehearse-pgvector) ;;
    *) echo "Unknown stage: $stage" >&2; exit 2 ;;
esac

# Gradle tasks, then optionally the boundary fixtures, on JDK 21.
backend() {
    local java_cmd=${JAVA_HOME:+$JAVA_HOME/bin/}java
    if "$java_cmd" -version 2>&1 | grep -E 'version "21[."]' >/dev/null; then
        (cd backend && ./gradlew "$@" --console=plain)
        if [[ "$stage" == all || "$stage" == static ]]; then scripts/split/boundaries.sh; fi
    else
        echo "Using the repository JDK 21 container for split verification"
        local then_run=:
        if [[ "$stage" == all || "$stage" == static ]]; then then_run=../scripts/split/boundaries.sh; fi
        docker compose -f docker-compose.test.yml run -T --rm backend-check bash -ec "
            ./gradlew $* --console=plain
            $then_run
        "
    fi
}

if [[ "$stage" == all || "$stage" == static ]]; then
    python3 -m unittest discover -s scripts/split
    python3 scripts/split/history.py
    # The optional monitoring overlay is reviewed here and started by nothing below.
    SPLIT_SECRETS=/nonexistent docker compose -f compose.split.yml -f compose.split.web.yml -f compose.split.metrics.yml \
        --profile provision config --format json |
        SPLIT_SECRETS=/nonexistent python3 scripts/split/verify_stack.py --web --metrics
    backend :splitBootJars :service-auth:test
else
    backend :splitBootJars
fi
python3 scripts/split/artifacts.py
if [[ "$stage" == all || "$stage" == rehearse ]]; then
    scripts/split/rehearse.sh
fi
if [[ "$stage" == all || "$stage" == rehearse-pgvector ]]; then
    SPLIT_POSTGRES=pgvector/pgvector:pg17@sha256:5b07d56d9dff59b4dcfa6bb385f1870c9c4a2f30389bab4444e8d361e0739061 scripts/split/rehearse.sh
fi
