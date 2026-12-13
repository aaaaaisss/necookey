#!/bin/bash
# port-eval2.sh: WT=worktree で場所を変えられる版（2026-12-11）
# port-eval.sh NAME : nk-corr worktree（nk-port-1210）で corr/in/reg/dia/dev/screen/names をダンプ＋訂正ログ学習評価。heavy.sh 経由で呼ぶ。
N=$1; S=/workspace/work/necookey-overnight-1209/sets; C=/workspace/work/nk-corr-eval/sets/corr.tsv
A=${WT:-/workspace/work/nk-corr}/app/src/main/assets/reading_fix
WT=${WT:-/workspace/work/nk-corr}; cd $WT
export JAVA_HOME=/workspace/work/ime/tools/jdk-17.0.20.1+1 GRADLE_USER_HOME=/workspace/work/ime/gradle-home
export NK_ODDREAD=$A/odd_a.tsv NK_ODDREAD_B=$A/odd_b.tsv NK_KNOBS=${KNOBS:-odd=3000,oddk=300,oddb=1000} NK_FEAT=1 NK_ENTRYDROP=1 NK_NAMES=1
export NK_CORR_LOG=/workspace/work/nk-corr-eval/corr-log-learn.tsv NK_CORR_OUT=/workspace/work/nk-corr-eval/rank NK_CORR_TAG=$N
export NK_LATTICE_COST=/workspace/work/ime/eval/lc_np1m.slc NK_DUMP_DIR=/workspace/work/nk-port-eval/dump/$N NK_LEGACY=0 NK_RERANK_DIR=${RERANK:-/workspace/work/ime/slm_h56} NK_SCREEN=1
export NK_DUMP_SETS="corr=$C;in=$S/in.tsv;reg=$S/reg.tsv;dia=$S/dia.tsv;dev=$S/dev.tsv;screen=$S/screen1209.tsv;names=$S/screen_names.tsv;hai=/workspace/work/nk-port-eval/sets/hai.tsv${EXTRA_SETS:-}"
mkdir -p $NK_DUMP_DIR
eval "timeout 5400 ./gradlew --no-daemon --max-workers=1 :app:testFullStandardDebugUnitTest --rerun --tests '*SumireNbestDumpTest*' --tests '*CorrectionRankEvalTest*' ${EXTRA_TESTS:-} -PnecookeyAbi=arm64-v8a"
rc=$?
PYTHONPATH=/workspace/work/ime/lm/py python3 /workspace/work/bin/port-cmp.py ${PREV:-base} $N > /workspace/work/nk-port-eval/cmp-$N.txt 2>&1
exit $rc
