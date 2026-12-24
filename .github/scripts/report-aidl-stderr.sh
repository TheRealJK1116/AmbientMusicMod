#!/usr/bin/env bash
# Re-runs the exact `aidl` invocation AGP logged and reports its stderr.
#
# AGP's ProcessException only echoes the command line, so the parser message
# that explains the failure never reaches the build log. Replaying the command
# recovers it.
#
# Usage: report-aidl-stderr.sh <build-log>
set -uo pipefail

log="${1:?build log path required}"

args="$(grep -o 'with arguments {.*}' "$log" | head -1 | sed 's/with arguments {//; s/}$//')"
[ -n "$args" ] || exit 0

aidl_bin="$(grep -o 'Error while executing process [^ ]*aidl' "$log" | head -1 | sed 's/Error while executing process //')"
if [ -z "$aidl_bin" ] || [ ! -x "$aidl_bin" ]; then
  aidl_bin="$(command -v aidl || true)"
fi
[ -n "$aidl_bin" ] || exit 0

# Paths in the logged argument list never contain spaces, so word splitting is safe
output="$($aidl_bin $args 2>&1)"
[ -n "$output" ] || exit 0

output="${output//$'\r'/}"
output="${output//$'\n'/%0A}"
printf '::error::%s\n' "aidl reported:$output"
exit 0
