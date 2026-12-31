#!/usr/bin/env bash
# Host only. Plain JVM tests of :core. Never configures the Android modules.
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?JDK 17}" "${GRADLE:?Gradle 8.11.1 launcher}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/../.local/gradle-home}"
# Optional read-only cache of a sibling worktree, to avoid downloading the same artifacts again.
if [ -n "${VP_RO_CACHE:-}" ]; then export GRADLE_RO_DEP_CACHE="$VP_RO_CACHE"; fi
exec bash heavy.sh "$GRADLE" --no-daemon --console plain -PhostOnly=true :core:check "$@"
