#!/bin/bash
# ev.sh NAME [extra test args]: port-eval2.sh を nk-merge・h57s 表で、画面のひらがなセットと訂正ログ（私的）を足して（2026-12-13 画面の本文ノード）
N=$1; shift
export WT=/workspace/work/nk-merge RERANK=/workspace/work/h57/tab/h57s PREV=${PREV:-m2p}
export EXTRA_SETS=";hira=/workspace/work/necookey-overnight-1209/sets/screen_hira1213.tsv;cl=/workspace/work/private/cl1213.tsv"
export EXTRA_TESTS="$* ${SLM_PROP:--PsumireLmTable=false}"
bash /workspace/work/bin/port-eval2.sh $N
