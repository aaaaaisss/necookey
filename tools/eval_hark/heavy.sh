#!/bin/bash
# Usage: heavy.sh <name> <command...>
# Runs one heavy job at a time (gradle, big python). Waits for lock and for >=3GB free RAM.
# Log: /workspace/work/logs/<name>.log ; exit code: /workspace/work/logs/<name>.done
name=$1; shift
mkdir -p /workspace/work/logs
log=/workspace/work/logs/$name.log
rm -f /workspace/work/logs/$name.done
(
  flock 9
  while [ "$(awk '/MemAvailable/{print int($2/1048576)}' /proc/meminfo)" -lt 3 ]; do sleep 20; done
  echo "[start $(date '+%F %T')] $*" >> "$log"
  "$@" >> "$log" 2>&1; rc=$?
  echo "[end $(date '+%F %T') rc=$rc]" >> "$log"
  echo $rc > /workspace/work/logs/$name.done
) 9>/tmp/heavy.lock
