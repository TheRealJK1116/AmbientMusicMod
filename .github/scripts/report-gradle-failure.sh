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

# Workflow commands are single-line: the entire message must ride on the line
# that follows `::error::`, so newlines become %0A and carriage returns go away.
excerpt="${excerpt//$'\r'/}"
excerpt="${excerpt//$'\n'/%0A}"

printf '::error::%s\n' "Gradle exited with code $status%0A$excerpt"
exit 0
