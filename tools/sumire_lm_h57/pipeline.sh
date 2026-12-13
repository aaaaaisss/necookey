#!/bin/bash
# pipeline.sh : 数えの全段（済みは飛ばす）。1 回 1100 秒まで、残りは次回。
cd /workspace/work/h57; st=$(date +%s)
run() { now=$(date +%s); if [ $((now-st)) -gt 1000 ]; then echo "BUDGET stop before: $*"; exit 3; fi; echo "+ $*"; "$@" || { echo "FAIL $*"; exit 1; }; }
for p in $(seq -w 0 23); do [ -f cas/d$p.npy ] || run python3 prep_cas.py part $p; done
for i in 0 1 2 3 4 5 6 7 8; do [ -f cc/ex$i.npy ] || run python3 rss.py python3 prep_cc.py $i; done
[ -f vocab/cmap23.npy ] || run python3 rss.py python3 vocab.py 450000
[ -f held/hg_c.npy ] || run python3 prep_held.py
for i in 0 1 2 3 4 5 6 7 8; do for k in c w; do [ -f cnt/G$k/p$i.done ] || run python3 rss.py python3 count.py A G $k $i; done; done
for p in $(seq -w 0 23); do for c in A B; do for k in c w; do [ -f cnt/$c$k/p$p.done ] || run python3 count.py A $c $k $p; done; done; done
for c in G A B; do for k in 1 2 3 4; do [ -f kept/${c}wk$k.done ] || run python3 rss.py python3 count.py B $c w $k; done; for k in 1 2 3 4 5; do [ -f kept/${c}ck$k.done ] || run python3 rss.py python3 count.py B $c c $k; done; done
echo PIPELINE-ALLDONE
