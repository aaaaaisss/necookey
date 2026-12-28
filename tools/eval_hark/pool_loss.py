#!/usr/bin/env python3
"""pool_loss.py SET.tsv POOL_PREFIX SCORES_PREFIX: プール内順位付け負けの分析（計測用）。

対象: 正解がプール内 2〜5 位（poolRank 1..4）にあるのに最終1位が lenient 不可の文。
1位（最終出力）との差分型と、生の h57 点差（ボーナス・歯止め前、scoreSink）の分布を出す。
POOL_PREFIX は .pool.tsv/.stages.tsv、SCORES_PREFIX は .scores.tsv を持つ接頭辞
（点は pgm 等の後段に依らないので、別実行の scores でもよい）。
"""
import sys, os, re, collections, statistics
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import load_meta, lenient_eq, nfkc

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KATA = re.compile(r'^[ァ-ヺー・]+$')
HIRA = re.compile(r'^[ぁ-ゖー・]+$')
DIGIT = re.compile(r'[0-9０-９]')


def char_type(s):
    if DIGIT.search(s):
        return '数字含み'
    if KANJI.search(s) and re.search(r'[ぁ-ゖァ-ヺ]', s):
        return '漢字+かな'
    if KANJI.search(s):
        return '漢字'
    if KATA.match(s):
        return 'カタカナ'
    if HIRA.match(s):
        return 'ひらがな'
    return 'その他'


def main():
    meta = load_meta(sys.argv[1])
    pool_prefix, scores_prefix = sys.argv[2], sys.argv[3]
    pool = {}
    for line in open(pool_prefix + '.pool.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 7 and f[0] != 'id':
            pool[f[0]] = dict(cat=f[1], gold=f[2], rank=int(f[3]), lattice=f[5], final=f[6])
    stages = {}
    for line in open(pool_prefix + '.stages.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            names = f[2:]
            continue
        if len(f) >= 2 + len(names):
            stages[f[0]] = dict(zip(names, f[2:2 + len(names)]))
    scores = collections.defaultdict(dict)  # id -> string -> (score, tokens, readings)
    for line in open(scores_prefix + '.scores.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 6 and f[0] != 'id':
            scores[f[0]][f[2]] = (float(f[3]), f[4].split('/'), f[5].split('/'))

    sel = []
    for i, p in pool.items():
        exp = meta[i]['exp']
        if 1 <= p['rank'] <= 4 and not any(lenient_eq(p['final'], x) for x in exp):
            sel.append(i)
    print(f'対象: 正解プール2〜5位で最終lenient不可 = {len(sel)}件')
    print('正解プール順位:', dict(sorted(collections.Counter(pool[i]['rank'] + 1 for i in sel).items())))

    diff_types = collections.Counter()
    type_pairs = collections.Counter()
    margins, margins_top = [], []
    h57_ranks = collections.Counter()
    lost_stage = collections.Counter()
    examples = collections.defaultdict(list)
    no_score = 0
    for i in sel:
        p = pool[i]
        exp = meta[i]['exp']
        gold = next((x for x in exp if x in scores[i]), exp[0])
        # NFKC ゆれで scores に無い場合は正規化一致を探す
        if gold not in scores[i]:
            gold = next((s for s in scores[i] if nfkc(s) == nfkc(gold)), gold)
        fin = p['final']
        if fin not in scores[i]:
            fin = next((s for s in scores[i] if nfkc(s) == nfkc(fin)), fin)
        if gold not in scores[i] or fin not in scores[i]:
            no_score += 1
            continue
        gs, gt, gr = scores[i][gold]
        fs, ft, fr = scores[i][fin]
        margins.append(gs - fs)
        ranked = sorted(scores[i].values(), key=lambda v: -v[0])
        margins_top.append(gs - ranked[0][0])
        h57_rank = 1 + sum(1 for v in scores[i].values() if v[0] > gs)
        h57_ranks[min(h57_rank, 11)] += 1
        # 差分型
        if gr == fr:
            diffs = [(a, b) for a, b in zip(gt, ft) if a != b]
            if len(diffs) == 1:
                a, b = diffs[0]
                dt = '同区切り1区間'
                type_pairs[f'{char_type(b)}→{char_type(a)}（出力→正解）'] += 1
            elif len(diffs) == 2:
                dt = '同区切り2区間'
            else:
                dt = f'同区切り{len(diffs)}区間'
        else:
            # 読み区間の境界集合の違い
            def bounds(reads):
                s, pos = set(), 0
                for r in reads[:-1]:
                    pos += len(r)
                    s.add(pos)
                return s
            dt = '区切り違い' if bounds(gr) != bounds(fr) else '同境界・区間数違い'
        diff_types[dt] += 1
        if len(examples[dt]) < 5:
            examples[dt].append(f"{i} 正解={gold} 出力={fin} h57差={gs-fs:.2f}")
        # どの段で正解が1位でなくなったか（sumirelm時点で既に負けているか）
        st = stages.get(i, {})
        if any(lenient_eq(st.get('sumirelm', ''), x) for x in exp):
            lost_stage['h57直後は正解→後段で壊れた'] += 1
        elif any(lenient_eq(st.get('lattice', ''), x) for x in exp):
            lost_stage['ラティス1位は正解→h57で交代'] += 1
        else:
            lost_stage['ラティス・h57とも不正解'] += 1

    print(f'点が取れた件数 {len(margins)}（取れない {no_score}）')
    print('差分型:', dict(diff_types.most_common()))
    print('同区切り1区間の表記種別:', dict(type_pairs.most_common()))
    print('負けた段:', dict(lost_stage.most_common()))
    print('正解のh57順位（11=11位以下）:', dict(sorted(h57_ranks.items())))
    if margins:
        ms = sorted(margins)
        print(f'h57点差（正解−最終出力）: 中央値 {statistics.median(ms):.2f} '
              f'平均 {statistics.mean(ms):.2f} 最小 {ms[0]:.2f} 最大 {ms[-1]:.2f}')
        for lo, hi, label in [(-99, -2, '<-2'), (-2, -1, '-2〜-1'), (-1, -0.5, '-1〜-0.5'),
                              (-0.5, 0, '-0.5〜0'), (0, 0.5, '0〜0.5'), (0.5, 99, '>0.5')]:
            print(f'  {label:8s} {sum(lo <= m < hi for m in ms)}')
        print(f'  |差|<0.5: {sum(abs(m) < 0.5 for m in ms)}  |差|<1: {sum(abs(m) < 1 for m in ms)}  '
              f'正解の方がh57点が高い（後段が壊した）: {sum(m > 0 for m in ms)}')
        mt = sorted(margins_top)
        print(f'h57点差（正解−h57最高点）中央値 {statistics.median(mt):.2f}')
    for dt, exs in examples.items():
        print(f'例[{dt}]:')
        for e in exs:
            print('  ' + e)


if __name__ == '__main__':
    main()
