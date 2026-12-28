#!/usr/bin/env python3
"""corpus_ratio.py: h57 表の口語/書き言葉成分の重み比率を振る小実験の表生成。

h57 は口語 LM (vlp=語, klp=文字) と CC-100 書き言葉 LM (wlp=語, xlp=文字) を
別素性として持ち、model.tsv の線形重みで混ぜている。学習コーパス本体が無い環境では
表の再学習はできないため、成分の重みを一律スケールして「混合比率」の代理実験を行う。
表サイズは不変。使い方:
  python3 corpus_ratio.py SRC_DIR DST_DIR PREFIXES SCALE   # 例: vlp,klp 1.25
DST_DIR には SRC_DIR へのシンボリックリンクと、重みだけ変えた model.tsv を置く。
"""
import os, sys

src, dst, prefixes, scale = sys.argv[1], sys.argv[2], tuple(sys.argv[3].split(',')), float(sys.argv[4])
os.makedirs(dst, exist_ok=True)
for name in os.listdir(src):
    if name == 'model.tsv':
        continue
    link = os.path.join(dst, name)
    if os.path.lexists(link):
        os.remove(link)
    os.symlink(os.path.abspath(os.path.join(src, name)), link)
with open(os.path.join(src, 'model.tsv'), encoding='utf-8') as f, \
     open(os.path.join(dst, 'model.tsv'), 'w', encoding='utf-8') as out:
    for line in f:
        c = line.rstrip('\n').split('\t')
        if c[0].startswith(prefixes):
            c[3] = repr(float(c[3]) * scale)
        out.write('\t'.join(c) + '\n')
print(dst, prefixes, scale)
