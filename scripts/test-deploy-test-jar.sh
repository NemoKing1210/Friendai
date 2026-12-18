#!/bin/sh
# Checks deployTestJar keeps the installed jar intact when staging fails and retires only stale Friendai names on success.
set -eu

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"
version=$(sed -n 's/^mod_version=//p' gradle.properties | head -1)
[ -n "$version" ] || { echo "mod_version missing" >&2; exit 1; }
built="friendai-$version.jar"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT INT TERM

# Successful deploy: replace older Friendai artifacts and leave unrelated launcher mods alone.
ok="$work/ok"
mkdir -p "$ok"
printf 'old' >"$ok/friendai-0.0.1.jar"
printf 'old' >"$ok/friendai-0.0.1.jar.sha256"
printf 'other' >"$ok/unrelated-mod.jar"
TEST_BUILD_PATH="$ok" ./gradlew deployTestJar --console=plain -q >"$work/ok.log" 2>&1
[ -f "$ok/$built" ] || { echo "new jar was not deployed: $(cat "$work/ok.log")" >&2; exit 1; }
[ ! -e "$ok/friendai-0.0.1.jar" ] || { echo "stale jar was not retired" >&2; exit 1; }
[ ! -e "$ok/friendai-0.0.1.jar.sha256" ] || { echo "stale checksum was not retired" >&2; exit 1; }
[ -f "$ok/unrelated-mod.jar" ] || { echo "unrelated mod was touched" >&2; exit 1; }
cmp -s "build/libs/$built" "$ok/$built" || { echo "deployed artifact differs from the built jar" >&2; exit 1; }

# Failed staging: a blocking path at the staging name must leave the working old jar and every unrelated file intact.
blocked="$work/blocked"
mkdir -p "$blocked/.$built.staging"
printf 'working' >"$blocked/friendai-0.0.0.jar"
printf 'other' >"$blocked/unrelated-mod.jar"
if TEST_BUILD_PATH="$blocked" ./gradlew deployTestJar --console=plain -q >"$work/blocked.log" 2>&1; then
    echo "deploy succeeded even though staging was blocked" >&2
    exit 1
fi
[ -f "$blocked/friendai-0.0.0.jar" ] || { echo "failed deploy removed the working jar" >&2; exit 1; }
[ ! -e "$blocked/$built" ] || { echo "failed deploy installed a partial jar" >&2; exit 1; }
[ -f "$blocked/unrelated-mod.jar" ] || { echo "failed deploy touched an unrelated mod" >&2; exit 1; }

echo "deployTestJar fixture passed"
