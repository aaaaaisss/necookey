#!/bin/bash
# ev-big.sh NAME: big 4,000 文の評価を「小表あり」（端末と同じ dep_cue/topic_vec/disc_rerank、dep=25,disc=200,topic=600）で。
# h57bigs（h57 表 s 採用時の基準 exact 2355・誤漢字 594）と同条件。ev.sh は小表なし（NK_DEPCUE/NK_TOPIC/NK_DISC 未設定＝3 表とも読まれない）なので big の基準値が変わる（2342/606）。
# 比較: python3 tools/eval_hark/up_cmp.py DUMP/OLD DUMP/NEW big tools/eval_hark/sets/big.tsv（DUMP=nk-port-eval/dump で実行）
N=$1; shift
W=${WT:-/workspace/work/nk-merge}; A=$W/app/src/main/assets
export WT=$W RERANK=${RERANK:-/workspace/work/h57/tab/h57s} PREV=${PREV:-h57bigs} NK_FEAT_ALL=1
export KNOBS="odd=3000,oddk=300,oddb=1000,dep=25,disc=200,topic=600${XK:-}" NK_DEPCUE=$A/dep_cue/dep_cue.nkt NK_TOPIC=$A/topic_vec NK_DISC=$A/disc_rerank
export EXTRA_SETS=";big=$W/tools/eval_hark/sets/big.tsv${EXTRA_SETS2:-}"
export EXTRA_TESTS="$* ${SLM_PROP:--PsumireLmTable=false}"
bash /workspace/work/bin/port-eval2.sh $N
