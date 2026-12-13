#!/bin/bash
W=/workspace/work/nk-merge; A=$W/app/src/main/assets
export WT=$W RERANK=/workspace/work/h57/tab/h57s PREV=hkk NK_FEAT_ALL=1
export KNOBS="odd=3000,oddk=300,oddb=1000,dep=25,disc=200,topic=600" NK_DEPCUE=$A/dep_cue/dep_cue.nkt NK_TOPIC=$A/topic_vec NK_DISC=$A/disc_rerank
export EXTRA_SETS=";g12=/workspace/work/guard1213/g12.tsv"
export EXTRA_TESTS="-PsumireLmTable=false"
bash /workspace/work/bin/port-eval2.sh gd12
