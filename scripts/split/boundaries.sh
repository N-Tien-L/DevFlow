#!/usr/bin/env bash
# Inject forbidden dependencies without editing the checkout.
set -euo pipefail
cd "$(dirname "$0")/../../backend"
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
reject() {
    local module=$1 dependency=$2 scope=${3:-runtimeOnly}
    cat > "$fixture/reject.gradle" <<SCRIPT
gradle.projectsEvaluated {
    def target = gradle.rootProject.project(":$module")
    def dep = "$dependency"
    target.dependencies.add("$scope", dep.contains(":") ? dep : gradle.rootProject.project(":" + dep))
}
SCRIPT
    if ./gradlew -I "$fixture/reject.gradle" :verifyModuleBoundaries --console=plain >"$fixture/result" 2>&1; then
        echo "Unexpectedly accepted $module -> $dependency" >&2
        exit 1
    fi
    grep -Eq 'Gateway cannot include database libraries|Gateway must not depend|Invalid runtime dependencies|Module boundary violation' "$fixture/result" ||
        { tail -30 "$fixture/result" >&2; exit 1; }
}
reject service-board auth-impl
reject gateway auth-api
reject service-auth app
reject gateway com.zaxxer:HikariCP:5.1.0 compileOnly
reject gateway org.hibernate.orm:hibernate-core:6.6.13.Final
reject gateway org.postgresql:r2dbc-postgresql:1.0.5.RELEASE
