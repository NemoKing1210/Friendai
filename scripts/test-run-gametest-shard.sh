#!/bin/sh
# Verifies scripts/run-gametest-shard.sh trusts only a real Gradle/GameTest success and keeps running after failures.
set -eu

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
script="$root/scripts/run-gametest-shard.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT INT TERM

mkdir -p "$work/scripts" "$work/.github"
cp "$script" "$work/scripts/run-gametest-shard.sh"
chmod +x "$work/scripts/run-gametest-shard.sh"
cat >"$work/.github/gametest-shards.json" <<'JSON'
{"shards":[{"name":"mixed","classes":["CompleteThenFail","NoTests","RequiredFailed","Success"]},
{"name":"passing","classes":["Success"]}]}
JSON
cat >"$work/gradlew" <<'SH'
#!/bin/sh
filter=""
daemon=0
for arg in "$@"; do
    case "$arg" in
        --daemon) daemon=1 ;;
        -Dfabric-api.gametest.filter=*) filter=${arg#*=} ;;
    esac
done
[ "$daemon" -eq 1 ] || { echo "shard script must reuse the Gradle daemon with --daemon" >&2; exit 3; }
class=${filter#friendai-gametest:}
class=${class%_*}
echo "$class" >>"$FAKE_LOG"
case "$class" in
    complete_then_fail)
        echo "========= 2 GAME TESTS COMPLETE"
        echo "All 2 required tests passed"
        exit 1
        ;;
    no_tests)
        echo "nothing ran"
        exit 0
        ;;
    required_failed)
        echo "========= 2 GAME TESTS COMPLETE"
        echo "1 required tests failed"
        echo "(Minecraft) friendai-gametest:required_failed_test failed at 1,2,3! boom"
        exit 0
        ;;
    success)
        echo "========= 2 GAME TESTS COMPLETE"
        echo "All 2 required tests passed"
        exit 0
        ;;
    *)
        exit 2
        ;;
esac
SH
chmod +x "$work/gradlew"

# The mixed shard must reject a post-test Gradle failure, missing tests and a required failure, while still running
# the valid class after them.
export FAKE_LOG="$work/mixed.log"
set +e
output=$(cd "$work" && scripts/run-gametest-shard.sh mixed 2>&1)
status=$?
set -e
[ "$status" -ne 0 ] || { echo "mixed shard passed after failures: $output" >&2; exit 1; }
for class in complete_then_fail no_tests required_failed success; do
    grep -qx "$class" "$FAKE_LOG" || { echo "class $class did not run: $output" >&2; exit 1; }
done
for class in complete_then_fail no_tests required_failed; do
    case " $output" in
        *"$class"*) ;;
        *) echo "missing failure report for $class: $output" >&2; exit 1 ;;
    esac
done
case "$output" in
    *"success: 2 passed"*) ;;
    *) echo "valid class was not reported as passed: $output" >&2; exit 1 ;;
esac

# Only the genuine exit-zero run with a positive COMPLETE line and no required failure passes.
export FAKE_LOG="$work/passing.log"
output=$(cd "$work" && scripts/run-gametest-shard.sh passing 2>&1)
case "$output" in
    *"success: 2 passed"*) ;;
    *) echo "passing shard was not reported as passed: $output" >&2; exit 1 ;;
esac
echo "run-gametest-shard fixture passed"
