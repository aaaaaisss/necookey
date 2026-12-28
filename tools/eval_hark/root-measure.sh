#!/bin/bash
# root-measure.sh SET.tsv OUT_PREFIX: 根幹変更 第1段階「計測」（プールrecall要因分解＋段ごとの1位交代）。
# 小表あり条件（ev-big.sh と同じ KNOBS）。表の場所は環境変数で渡す:
#   NK_RERANK_DIR  SUMIRE-LM h57 表の dir（lm-data の sumire_lm_h57.zip 展開先）
#   NK_LATTICE_COST lc_np1m.slc
# Gradle が使える環境では通常の unit test として実行する。使えない環境では
# 変換器サブセットを kotlinc で手動コンパイルして JUnitCore で回す（レポート参照）。
set -eu
cd "$(dirname "$0")/../.."
A=$PWD/app/src/main/assets
export NK_ROOT_IN=$1 NK_ROOT_OUT=$2
export NK_KNOBS="odd=3000,oddk=300,oddb=1000,dep=25,disc=200,topic=600"
export NK_DEPCUE=$A/dep_cue/dep_cue.nkt NK_TOPIC=$A/topic_vec NK_DISC=$A/disc_rerank
export NK_ODDREAD=$A/reading_fix/odd_a.tsv NK_ODDREAD_B=$A/reading_fix/odd_b.tsv
export NK_SCREEN=1 NK_NAMES=1 NK_ENTRYDROP=1
./gradlew --no-daemon --max-workers=1 :app:testFullStandardDebugUnitTest \
  --tests '*RootMeasureTest*' -PsumireLmTable=false -PnecookeyAbi=arm64-v8a
python3 tools/eval_hark/root_measure.py "$1" "$2"
