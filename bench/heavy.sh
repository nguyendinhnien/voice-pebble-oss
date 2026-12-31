#!/usr/bin/env bash
# Host only. One heavy job at a time on the shared QA machine, capped at 2 GB and without swap.
set -euo pipefail
exec 9>>/tmp/vp-v02-heavy.lock
flock 9
need="${VP_NEED_MB:-1300}"
available() { free -m | awk '/^Mem:/{print $7}'; }
for _ in $(seq 60); do
    [ "$(available)" -ge $((need + 1500)) ] && break
    sleep 10
done
free -m >&2
[ "$(available)" -ge $((need + 1500)) ] || { echo "Not enough free memory, gave up" >&2; exit 75; }
systemd-run --user --scope --quiet -p MemoryMax=2G -p MemorySwapMax=0 -- "$@"
