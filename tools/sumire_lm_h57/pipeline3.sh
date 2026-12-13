#!/bin/bash
# pipeline3.sh : α・β の選定 → 表の書き出し（54MB 目安 h57s・100MB 目安 h57l）→ ダンプに特徴を付ける。済みは飛ばす。
cd /workspace/work/h57; st=$(date +%s)
run() { now=$(date +%s); if [ $((now-st)) -gt 800 ]; then echo "BUDGET stop before: $*"; exit 3; fi; echo "+ $*"; "$@" || { echo "FAIL $*"; exit 1; }; }
[ -f tune.json ] || run python3 rss.py python3 tune.py
[ -f cfg_l.json ] || run python3 mkcfg.py
for t in s l; do [ -f tab/h57$t/model.tsv ] || run python3 rss.py python3 export.py cfg_$t.json tab/h57$t; done
D=/workspace/work/disc-train/dump/s1; S=/workspace/work/necookey-overnight-1209/sets
for t in s l; do
  for e in "in:$S/in.tsv" "reg:$S/reg.tsv" "dia:$S/dia.tsv" "dev:$S/dev.tsv" "corr:/workspace/work/nk-corr-eval/sets/corr.tsv" "screen:$S/screen1209.tsv" "names:$S/screen_names.tsv"; do
    n=${e%%:*}; f=${e#*:}; [ -f feat/h57$t/ev_$n.npz ] || run python3 featdump.py tab/h57$t feat/h57$t ev_$n $D/$n $f; done
  for n in trf01 tr02 trf00 tr03 tr04 tr05 tr06 tr07; do [ -f feat/h57$t/$n.npz ] || run python3 rss.py python3 featdump.py tab/h57$t feat/h57$t $n $D/$n; done
done
echo PIPELINE-ALLDONE
