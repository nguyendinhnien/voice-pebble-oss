#!/usr/bin/env bash
# Host only. Small JVM jobs that may run beside a heavy one: 1 GB at most, no swap, low priority.
set -euo pipefail
available="$(free -m | awk '/^Mem:/{print $7}')"
[ "$available" -ge 2500 ] || { echo "Only $available MB free, not started" >&2; exit 75; }
exec nice -n 10 systemd-run --user --scope --quiet -p MemoryMax=1G -p MemorySwapMax=0 -- "$@"
