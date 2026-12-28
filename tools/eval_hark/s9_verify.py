#!/usr/bin/env python3
"""S9検証・修正型の影評価（2026-12-27）。

古典最終答えをS9が区間単位で検証し、食い違う区間だけを
候補プール由来区間候補（segments.tsv）にある表記へ修正する形を測る。
- 学習・ユーザー辞書・確定区間の保護は、big/最小対では該当データが無いため
  「かな/表記ゆれだけの差分（lenient一致chunk）は触らない」で代替する。
- 修正chunkは、S9側表記が区間候補集合にある場合のみ採用（読み対応の代理）。
  表現バンク由来は最小対では画面文中の部分文字列一致で代替。
- マージンはS9区間マージン（chunkに重なるspanの最小値）で閾値を振る。

使い方: s9_verify.py big|mp [--cases-out FILE]
big: big.tsv + eval-out6/big_base.{pool,segments}.tsv + eval-out9/big_s9.out.tsv
mp : minimal_pairs_tune.tsv + eval-out6/mp_tune_base.* + eval-out8/s9_ctx.out.tsv
     （UIノイズ条件は eval-out9/mp_uinoisy_s9.out.tsv / mp_filtered_s9.out.tsv）
判定: exact/誤漢字(lenient不可)/全部かな化/高い誤り、古典比 直し/壊し生件数と重み付き。
2次チェック（A/B/C）は --cases-out の変更事例を目視分類して別途数える。
"""
import sys, os, re, difflib, collections, unicodedata
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ev2 import lenient_eq, nfkc
from repair_cost import repair_cost

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
NON_CORE = re.compile(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]')
KANA = re.compile(r'^[ぁ-ゖァ-ヺー・]+$')


def is_all_kana(s):
    core = NON_CORE.sub('', nfkc(s))
    return bool(core) and not KANJI.search(core) and bool(KANA.match(core))


def load_big():
    rows = {}
    for line in open(f'{REPO}/tools/eval_hark/sets/big.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        rows[c[0]] = dict(ctx=c[2], reading=c[3], exp=c[4].split('|'), screen='')
    return rows


def load_mp():
    import csv
    rows = {}
    for r in csv.DictReader(open(f'{TOOLS}/eval-out6/minimal_pairs_tune.tsv', encoding='utf-8'),
                             delimiter='\t'):
        if r['subtype'] == 'notation':
            continue
        rows[r['id']] = dict(ctx=r['context'], reading=r['reading'],
                             exp=r['expected'].split('|'), screen=r['screen'],
                             pair=r['pair_id'], kind=r['kind'])
    return rows


def load_pool(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 7:
            continue
        d[f[0]] = dict(rank=int(f[3]), final=f[6])
    return d


def load_segments(path):
    d = collections.defaultdict(set)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 5:
            continue
        d[f[0]].add(nfkc(f[4]))
    return d


def load_s9(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 3:
            continue
        spans = []
        if len(f) > 3 and f[3]:
            for part in f[3].split('/'):
                surf, _, m = part.rpartition(':')
                try:
                    spans.append((surf, float(m)))
                except ValueError:
                    spans.append((part, 0.0))
        d[f[0]] = dict(out=f[1], margin=float(f[2]), spans=spans)
    return d


def span_margins(s9):
    """S9出力の各文字位置→属するspanのマージン。"""
    pos = []
    for surf, m in s9['spans']:
        pos.extend([m] * len(surf))
    return pos


def correct(classical, s9, cand_surfaces, screen, th, require_cand=True):
    """検証・修正: 食い違うchunkだけ、条件を満たせばS9側へ置換。"""
    if nfkc(classical) == nfkc(s9['out']):
        return classical, 0
    sm = difflib.SequenceMatcher(None, classical, s9['out'], autojunk=False)
    margins = span_margins(s9)
    out, applied = [], 0
    for op, i1, i2, j1, j2 in sm.get_opcodes():
        if op == 'equal':
            out.append(classical[i1:i2])
            continue
        c_chunk, s_chunk = classical[i1:i2], s9['out'][j1:j2]
        chunk_margin = min(margins[j1:j2]) if j2 > j1 and margins else s9['margin']
        ok = chunk_margin >= th
        # 表記ゆれ・かな化だけの差分は触らない（表記レイヤーの仕事／保護の代替）
        if ok and c_chunk and s_chunk and lenient_eq(c_chunk, s_chunk):
            ok = False
        # 読み対応の代理: S9側表記が区間候補か画面表現にあること
        if ok and require_cand and s_chunk:
            if nfkc(s_chunk) not in cand_surfaces and s_chunk not in (screen or ''):
                ok = False
        if ok:
            out.append(s_chunk)
            applied += 1
        else:
            out.append(c_chunk)
    return ''.join(out), applied


def metrics(rows, outs, pool):
    exact = err = allkana = high = 0
    for i, r in rows.items():
        o = outs[i]
        if nfkc(o) in {nfkc(x) for x in r['exp']}:
            exact += 1
        elif not any(lenient_eq(o, x) for x in r['exp']):
            err += 1
        if is_all_kana(o) and any(KANJI.search(x) for x in r['exp']):
            allkana += 1
        if (not any(lenient_eq(o, x) for x in r['exp'])
                and repair_cost(o, r['exp'], pool[i]['rank']) == 'high'):
            high += 1
    return exact, err, allkana, high


def fix_break(rows, base, outs):
    fix = brk = 0
    cases = []
    for i, r in rows.items():
        if nfkc(base[i]) == nfkc(outs[i]):
            continue
        b_ok = any(lenient_eq(base[i], x) for x in r['exp'])
        o_ok = any(lenient_eq(outs[i], x) for x in r['exp'])
        if o_ok and not b_ok:
            fix += 1
            cases.append(('fix', i, r, base[i], outs[i]))
        elif b_ok and not o_ok:
            brk += 1
            cases.append(('break', i, r, base[i], outs[i]))
        else:
            cases.append(('neutral', i, r, base[i], outs[i]))
    return fix, brk, cases


def run(label, rows, pool, segs, s9, cases_out=None):
    base = {i: pool[i]['final'] for i in rows}
    print(f'== {label} n={len(rows)}')
    print('古典最終 exact/誤/全部かな化/高い:', metrics(rows, base, pool))
    s9out = {i: s9[i]['out'] for i in rows}
    print('S9単独   exact/誤/全部かな化/高い:', metrics(rows, s9out, pool))
    all_cases = []
    for th in (0, 100, 300, 500, 1000, 2000, 3000):
        outs, applied = {}, 0
        for i, r in rows.items():
            outs[i], a = correct(base[i], s9[i], segs.get(i, set()), r['screen'], th)
            applied += a
        fix, brk, cases = fix_break(rows, base, outs)
        print(f'検証修正 th={th}: exact/誤/全部かな化/高い={metrics(rows, outs, pool)} '
              f'直し/壊し={fix}/{brk} 重み付き={fix - 2 * brk} 適用chunk={applied}')
        if th == 500:
            all_cases = cases
            if 'pair' in next(iter(rows.values())):
                pairs = collections.defaultdict(list)
                for i, r in rows.items():
                    pairs[r['pair']].append(nfkc(outs[i]) in {nfkc(x) for x in r['exp']})
                both = sum(1 for v in pairs.values() if all(v))
                bp = collections.defaultdict(list)
                for i, r in rows.items():
                    bp[r['pair']].append(nfkc(base[i]) in {nfkc(x) for x in r['exp']})
                print(f'  対両側: 古典{sum(1 for v in bp.values() if all(v))}/{len(pairs)} '
                      f'→ 検証修正th500 {both}/{len(pairs)}')
    # 文全体採用（上限参照）
    for th in (500, 1000, 2000):
        outs = {i: (s9[i]['out'] if s9[i]['margin'] >= th else base[i]) for i in rows}
        fix, brk, _ = fix_break(rows, base, outs)
        print(f'文全体採用 th={th}: exact/誤/全部かな化/高い={metrics(rows, outs, pool)} '
              f'直し/壊し={fix}/{brk} 重み付き={fix - 2 * brk}')
    if cases_out:
        with open(cases_out, 'w', encoding='utf-8') as fh:
            for kind, i, r, b, o in all_cases:
                fh.write(f"{kind}\t{i}\t{r['reading']}\t{'|'.join(r['exp'])}\t{b}\t{o}\n")
        print(f'cases(th500) -> {cases_out}: {collections.Counter(c[0] for c in all_cases)}')


if __name__ == '__main__':
    mode = sys.argv[1]
    cases_out = sys.argv[sys.argv.index('--cases-out') + 1] if '--cases-out' in sys.argv else None
    if mode == 'big':
        run('big 4000', load_big(),
            load_pool(f'{TOOLS}/eval-out6/big_base.pool.tsv'),
            load_segments(f'{TOOLS}/eval-out6/big_base.segments.tsv'),
            load_s9(f'{TOOLS}/eval-out9/big_s9.out.tsv'), cases_out)
    elif mode == 'mp':
        rows = load_mp()
        pool = load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv')
        segs = load_segments(f'{TOOLS}/eval-out6/mp_tune_base.segments.tsv')
        run('最小対調整用 S9左+画面(きれい)', rows, pool, segs,
            load_s9(f'{TOOLS}/eval-out8/s9_ctx.out.tsv'), cases_out)
        for name, label in (('mp_uinoisy', 'UIノイズ入り画面そのまま'),
                            ('mp_filtered', 'UIノイズ除去後(構造化相当)')):
            p = f'{TOOLS}/eval-out9/{name}_s9.out.tsv'
            if os.path.exists(p):
                run(f'最小対調整用 {label}', rows, pool, segs, load_s9(p))
