#!/usr/bin/env bash
# Runs Gradle test tasks and gives the failed classes one more run, so a test fails a cell only when it fails twice.
#
#   rerun-failed.sh <flags...> -- <tasks...>
#
# The first run is `gradlew --continue <tasks> <flags>`. When it fails, every failure Gradle reports has to be a test
# task with a failed test in the result XML this run wrote, or the script fails at once: a compile or resolve failure
# is never retried. Otherwise it runs `gradlew --continue <task> --tests <class>... <flags>` once over only the failed
# classes, then puts back the first run's XML of every class it did not run again, so the results stay whole. A green
# second run passes. Every test that failed the first time and passed the second is listed under Flaky tests in the
# job summary, each with a warning, whichever way the second run went.
# GRADLEW names another Gradle command, for the script's own test.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
gradlew=${GRADLEW:-./gradlew}
flags=()
while [ $# -gt 0 ] && [ "$1" != "--" ]; do
  flags+=("$1")
  shift
done
[ $# -gt 0 ] && shift
tasks=("$@")

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
touch "$work/before"

written() {
  find . -path '*/build/test-results/*' -not -path '*/test-results/karma/*' -name 'TEST-*.xml' -newer "$1" -print0
}

"$gradlew" --continue "${tasks[@]}" "${flags[@]}" 2>&1 | tee "$work/first.log"
[ "${PIPESTATUS[0]}" -eq 0 ] && exit 0

rerun=()
while IFS= read -r arg; do rerun+=("$arg"); done < <(written "$work/before" | python3 "$here/failed-tests.py" --rerun-args -)
if [ ${#rerun[@]} -eq 0 ]; then
  echo "::error::The build failed with no failed test in its results, so nothing runs again."
  exit 1
fi

failures=$(grep -c '^\* What went wrong:' "$work/first.log")
failed_tasks=$(grep -oE "^Execution failed for task '[^']+'" "$work/first.log" | sed -E "s/.*'([^']+)'/\1/" | sort -u)
if [ "$failures" -eq 0 ] || [ "$failures" -ne "$(printf '%s' "$failed_tasks" | grep -c .)" ]; then
  echo "::error::The build failed for a reason other than a test task, so nothing runs again."
  exit 1
fi
for task in $failed_tasks; do
  if ! printf '%s\n' "${rerun[@]}" | grep -qxF "$task"; then
    echo "::error::$task failed with no failed test in its results, so nothing runs again."
    exit 1
  fi
done

failed_names() {
  written "$1" | GITHUB_STEP_SUMMARY='' python3 "$here/failed-tests.py" - | sed -e 's/^FAIL //' -e 's/: .*//' | sort -u
}

failed_names "$work/before" >"$work/first.txt"
written "$work/before" | tar --null -T - -cf "$work/first.tar"
mkdir "$work/first"
tar -xf "$work/first.tar" -C "$work/first"

echo "Running the failed classes again: ${rerun[*]}"
touch "$work/again"
"$gradlew" --continue "${rerun[@]}" "${flags[@]}"
status=$?
failed_names "$work/again" >"$work/again.txt"
flaky=$(comm -23 "$work/first.txt" "$work/again.txt")

(cd "$work/first" && find . -type f) | while IFS= read -r path; do
  if [ ! -e "$path" ]; then
    mkdir -p "$(dirname "$path")"
    cp "$work/first/$path" "$path"
  fi
done

if [ -n "$flaky" ]; then
  {
    echo "### Flaky tests"
    echo
    echo "Failed once and passed when their classes ran again."
    echo
    printf '%s\n' "$flaky" | sed 's/.*/- `&`/'
  } >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
  printf '%s\n' "$flaky" | sed 's/.*/::warning::Flaky test &, failed once and passed when its class ran again./'
fi
[ "$status" -eq 0 ]
