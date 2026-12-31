#!/usr/bin/env bash
# bench/deadline.sh MINUTE COMMAND...
#
# Runs the command no longer than until that minute of the job, so that what follows still has its time: the logs must
# reach the evidence before the job limit ends everything. BEGAN is when the job began, in seconds. Without it the command
# gets all of those minutes, and the limit of the step holds. NOW replaces the clock in tests.
set -euo pipefail
minute="${1:?minute}"
shift
now="${NOW:-$(date +%s)}"
left=$(( ${BEGAN:-$now} + minute * 60 - now ))
echo "Minute $(( (now - ${BEGAN:-$now}) / 60 )) of the job. $left s left until minute $minute."
code=124
if [ "$left" -gt 0 ]; then
    code=0
    timeout --kill-after=20 "$left" "$@" || code=$?
fi
case "$code" in 124|137) echo "::error::Stopped at minute $minute of the job, to leave time for the logs: $*" ;; esac
exit "$code"
