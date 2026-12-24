#!/usr/bin/env bash
# Surfaces a Gradle failure as a single GitHub Actions error annotation.
#
# The raw job log is hosted on storage that is not always retrievable from
# outside GitHub, which leaves a failed build with no readable diagnosis. This
# packs the useful excerpt into one annotation so it comes back through the
# Checks API instead.
#
# Usage: report-gradle-failure.sh <build-log> <exit-code>
set -uo pipefail

log="${1:?build log path required}"
status="${2:-unknown}"

excerpt="$(
  {
    grep -m1 -A15 'What went wrong' "$log" || true
    echo '---'
    grep -m1 -A8 -B2 '^e: ' "$log" || true
    echo '---'
    grep -m6 -E 'Execution failed for task|Could not resolve|Caused by:|error: |FAILURE:' "$log" || true
    echo '--- tail of log ---'
    tail -30 "$log"
  } | head -90
)"

# Workflow commands are single-line: newlines become %0A, carriage returns go
# away, and a stray sequence could otherwise truncate the message.
excerpt="${excerpt//$'\r'/}"
excerpt="${excerpt//$'\n'/%0A}"

printf '::error::Gradle exited with code %s\n%s\n' "$status" "$excerpt"
exit 0
