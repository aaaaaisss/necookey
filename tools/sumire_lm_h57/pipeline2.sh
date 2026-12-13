#!/bin/bash
# pipeline2.sh : 数えの後段（フレーム・共起対の数えと併合、書き言葉の学習対とダンプ、held の選定）。済みは飛ばす。
cd /workspace/work/h57; st=$(date +%s)
run() { now=$(date +%s); if [ $((now-st)) -gt 900 ]; then echo "BUDGET stop before: $*"; exit 3; fi; echo "+ $*"; "$@" || { echo "FAIL $*"; exit 1; }; }
for i in 0 1 2 3 4 5 6 7 8; do [ -f cnt/Gpr/p$i.done ] || run python3 rss.py python3 fp.py G $i; done
for p in $(seq -w 0 23); do for c in A B; do [ -f cnt/${c}pr/p$p.done ] || run python3 fp.py $c $p; done; done
for c in G A B; do for k in fr pr; do [ -f kept/${c}${k}k1.done ] || run python3 rss.py python3 count.py B $c $k 1; done; done
[ -f /workspace/work/disc-train/pairs/trf01.tsv ] || run python3 mkformal.py
P=/workspace/work/disc-train/dump/s1/trf01/cands.tsv.psc
if [ ! -f $P ]; then
  n=$(cat dumpf.try 2>/dev/null || echo 0); [ $n -ge 2 ] && { echo "FAIL dump tried twice"; exit 1; }
  echo $((n+1)) > dumpf.try; echo "+ dump trf00/trf01 (setsid, holds heavy lock via fd 9)"
  setsid bash -c '/workspace/work/disc-train/run_dump.sh s1 "trf00=/workspace/work/disc-train/pairs/trf00.tsv;trf01=/workspace/work/disc-train/pairs/trf01.tsv" > /workspace/work/logs/h57-dumpf.log 2>&1' < /dev/null &
  echo "BUDGET dump started"; exit 3
fi
echo PIPELINE-ALLDONE
