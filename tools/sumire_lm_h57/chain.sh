#!/bin/bash
# chain.sh NAME SCRIPT N : SCRIPT を heavy.sh で 1150 秒ずつ最大 N 回（ALLDONE か FAIL で止める）
N=$1; S=$2; M=$3
for i in $(seq 1 $M); do
  /workspace/work/bin/heavy.sh $N timeout 1150 $S
  tail -3 /workspace/work/logs/$N.log | grep -q 'ALLDONE' && { echo CHAIN-OK >> /workspace/work/logs/$N.log; exit 0; }
  tail -5 /workspace/work/logs/$N.log | grep -q 'FAIL\|Traceback\|Error' && { echo CHAIN-FAIL >> /workspace/work/logs/$N.log; exit 1; }
done
