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
    grep -m1 -A40 'What went wrong' "$log" || true
    echo '---'
    grep -m1 -A8 -B2 '^e: ' "$log" || true
    echo '---'
    grep -m8 -E 'Execution failed for task|Could not resolve|Caused by:|error: |FAILURE:' "$log" || true
    echo '--- compiler diagnostics ---'
    # aidl/javac/kotlinc put their real message on a line of its own, which the
    # AGP ProcessException above does not always include
    grep -m10 -E '\.aidl:[0-9]+|syntax error|unexpected|unknown annotation|not a valid|unrecognized' "$log" || true
    echo '--- tail of log ---'
    tail -60 "$log"
  } | head -220
)"

# Workflow commands are single-line: the entire message must ride on the line
# that follows `::error::`, so newlines become %0A and carriage returns go away.
excerpt="${excerpt//$'\r'/}"
excerpt="${excerpt//$'\n'/%0A}"

printf '::error::%s\n' "Gradle exited with code $status%0A$excerpt"
exit 0
