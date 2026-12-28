#!/usr/bin/env python3
"""prefix_eval.py PREFIX_IN.tsv OUT_PREFIX: 未完成入力（接頭辞）の補完順位の切り分け。

接頭辞読みに対する1位が、正解表記の接頭辞として妥当か（gold prefix 互換）を測る。
- 互換: 1位が正解の接頭辞、または正解が1位の接頭辞（補完が先走り）、
  または末尾1区間だけ違う（未完成区間の途中）。
  厳密版は「1位が正解の接頭辞」だけ。
- プール内互換候補の最良順位（poollist）: 補完として正しい候補が何位にいるか。
- 読み長比（接頭辞長/全文長）帯別、末尾が助詞/活用途中などの型別。
既定挙動は変えない（オフライン測定のみ）。報告用候補は含めない前提の入力を使う。"""
import sys, os, collections
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import nfkc

PARTICLES = set('はがをにへとでもやの')


def load_stages(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] != 'id':
            d[f[0]] = f[-1]
    return d


def load_poollist(path):
    d = collections.defaultdict(list)
    if not os.path.exists(path):
        return d
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 3:
            continue
        # 形式は環境で揺れるため、表記らしい列を最後から探す
        d[f[0]].append(f)
    return d


def compat(out, gold):
    o, g = nfkc(out), nfkc(gold)
    if g.startswith(o):
        return 'strict'
    if o.startswith(g):
        return 'overshoot'
    # 共通接頭辞が1位の末尾2字以内まで来ていれば未完成区間の途中とみなす
    k = 0
    while k < min(len(o), len(g)) and o[k] == g[k]:
        k += 1
    if k >= max(1, len(o) - 2):
        return 'tail'
    return 'bad'


def main():
    inp, prefix = sys.argv[1], sys.argv[2]
    stages = load_stages(prefix + '.stages.tsv')
    rows = []
    for line in open(inp, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 5:
            continue
        sid, k = f[0].rsplit('@', 1)
        rows.append((sid, int(k), f[3], f[4]))
    full_len = {}
    for sid, k, reading, _ in rows:
        full_len[sid] = max(full_len.get(sid, 0), k)
    bands = collections.Counter()
    band_n = collections.Counter()
    kinds = collections.Counter()
    kind_n = collections.Counter()
    bad_examples = []
    for sid, k, reading, gold in rows:
        out = stages.get(f'{sid}@{k}', '')
        if not out:
            continue
        c = compat(out, gold.split('|')[0])
        ratio = k / full_len[sid]
        band = '0-0.33' if ratio <= 0.34 else '0.34-0.66' if ratio <= 0.67 else '0.67-0.99' if ratio < 1 else 'full'
        bands[(band, c)] += 1
        band_n[band] += 1
        kind = '末尾助詞' if reading and reading[-1] in PARTICLES else '末尾その他'
        if reading.endswith(('って', 'てる', 'てた', 'ない', 'たい', 'ます', 'です')):
            kind = '活用・文末途中'
        kinds[(kind, c)] += 1
        kind_n[kind] += 1
        if c == 'bad' and ratio >= 0.5 and len(bad_examples) < 15:
            bad_examples.append((sid, k, reading, gold, out))
    print(f'接頭辞 {sum(band_n.values())}件（文 {len(full_len)}件）')
    for band in ('0-0.33', '0.34-0.66', '0.67-0.99', 'full'):
        n = band_n[band]
        if not n:
            continue
        print(f"  読み長比 {band}: n={n} 厳密互換={bands[(band,'strict')]} ({bands[(band,'strict')]/n:.1%}) "
              f"先走り={bands[(band,'overshoot')]} 末尾途中={bands[(band,'tail')]} 悪い={bands[(band,'bad')]} ({bands[(band,'bad')]/n:.1%})")
    for kind in kind_n:
        n = kind_n[kind]
        print(f"  {kind}: n={n} 厳密互換={kinds[(kind,'strict')]} ({kinds[(kind,'strict')]/n:.1%}) 悪い={kinds[(kind,'bad')]} ({kinds[(kind,'bad')]/n:.1%})")
    print('悪い例（読み長比>=0.5）:')
    for sid, k, reading, gold, out in bad_examples:
        print(f'  {sid}@{k} 読み={reading} 正解={gold} 1位={out}')


if __name__ == '__main__':
    main()
