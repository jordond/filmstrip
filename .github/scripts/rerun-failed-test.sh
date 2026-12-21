#!/usr/bin/env bash
# Checks rerun-failed.sh against a fake Gradle that writes result XML the way a test task does, one scenario per
# temporary checkout. The fake clears a test task's results before it writes them, as Gradle does.
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/rerun-failed.sh"
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
failed=0

cat >"$root/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "$*" >>calls.txt
run=$(wc -l <calls.txt | tr -d ' ')
case "$SCENARIO $run" in
  "green 1") exit 0 ;;
  "compile 1")
    printf '* What went wrong:\nExecution failed for task %s.\n' "':mod:compileKotlinJvm'"
    exit 1
    ;;
esac
results=mod/build/test-results/jvmTest
rm -rf "$results"
mkdir -p "$results"
suite() {
  local outcome=""
  [ "$2" = red ] && outcome='<failure message="boom">boom</failure>'
  printf '<testsuite name="io.x.%s"><testcase classname="io.x.%s" name="works">%s</testcase></testsuite>' \
    "$1" "$1" "$outcome" >"$results/TEST-io.x.$1.xml"
}
if [ "$run" = 1 ]; then
  suite ATest red
  suite BTest green
  [ "$SCENARIO" = partly ] && suite CTest red
  printf '* What went wrong:\nExecution failed for task %s.\n' "':mod:jvmTest'"
  if [ "$SCENARIO" = mixed ]; then
    printf '* What went wrong:\nExecution failed for task %s.\n' "':other:compileKotlinJvm'"
  fi
  exit 1
fi
if [ "$SCENARIO" = twice ]; then
  suite ATest red
  exit 1
fi
suite ATest green
if [ "$SCENARIO" = partly ]; then
  suite CTest red
  exit 1
fi
exit 0
EOF
chmod +x "$root/gradlew"

check() {
  local name=$1 actual=$2 expected=$3
  if [ "$actual" = "$expected" ]; then
    echo "ok    $name"
  else
    printf 'FAIL  %s\nexpected:\n%s\ngot:\n%s\n' "$name" "$expected" "$actual"
    failed=1
  fi
}

scenario() {
  local dir="$root/$1"
  mkdir -p "$dir/stale/build/test-results/jvmTest"
  printf '<testsuite><testcase classname="io.x.OldTest" name="old"><failure message="old"/></testcase></testsuite>' \
    >"$dir/stale/build/test-results/jvmTest/TEST-io.x.OldTest.xml"
  touch -t 202001010000 "$dir/stale/build/test-results/jvmTest/TEST-io.x.OldTest.xml"
  : >"$dir/calls.txt"
  : >"$dir/summary.md"
  (cd "$dir" && SCENARIO=$1 GRADLEW="$root/gradlew" GITHUB_STEP_SUMMARY="$dir/summary.md" \
    bash "$script" -Pmedia -PtestShard=1/2 -- jvmTest -x :slow:jvmTest >"$dir/out.txt" 2>&1) && echo 0 || echo $?
}

check "green runs once" "$(scenario green)" "0"
check "green call" "$(cat "$root/green/calls.txt")" "--continue jvmTest -x :slow:jvmTest -Pmedia -PtestShard=1/2"

check "a compile failure is red at once" "$(scenario compile)" "1"
check "a compile failure runs nothing again" "$(wc -l <"$root/compile/calls.txt" | tr -d ' ')" "1"

check "a test and a compile failure are red at once" "$(scenario mixed)" "1"
check "a mixed failure runs nothing again" "$(wc -l <"$root/mixed/calls.txt" | tr -d ' ')" "1"

check "a test that passes the second time is green" "$(scenario flaky)" "0"
check "the second call runs only the failed class" "$(sed -n 2p "$root/flaky/calls.txt")" \
  "--continue :mod:jvmTest --tests io.x.ATest -Pmedia -PtestShard=1/2"
check "the first run's results come back" "$(ls "$root/flaky/mod/build/test-results/jvmTest")" \
  "TEST-io.x.ATest.xml
TEST-io.x.BTest.xml"
check "the rerun's results stand" "$(grep -c failure "$root/flaky/mod/build/test-results/jvmTest/TEST-io.x.ATest.xml" || true)" "0"
check "the flaky test is in the summary" "$(cat "$root/flaky/summary.md")" "### Flaky tests

Failed once and passed when their classes ran again.

- \`io.x.ATest.works\`"
check "the flaky test is a warning" "$(grep '^::warning::' "$root/flaky/out.txt")" \
  "::warning::Flaky test io.x.ATest.works, failed once and passed when its class ran again."

check "a test that fails twice is red" "$(scenario twice)" "1"
check "a test that fails twice runs twice" "$(wc -l <"$root/twice/calls.txt" | tr -d ' ')" "2"
check "a red rerun writes no flaky tests" "$(cat "$root/twice/summary.md")" ""

check "a class that fails twice beside a flaky one is red" "$(scenario partly)" "1"
check "both failed classes run again" "$(sed -n 2p "$root/partly/calls.txt")" \
  "--continue :mod:jvmTest --tests io.x.ATest --tests io.x.CTest -Pmedia -PtestShard=1/2"
check "a red rerun still lists the flaky test" "$(grep '^- ' "$root/partly/summary.md")" "- \`io.x.ATest.works\`"

exit $failed
