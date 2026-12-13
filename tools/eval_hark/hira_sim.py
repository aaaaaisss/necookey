#!/usr/bin/env python3
"""hira_sim.py DUMP/SET SETFILE [cat] : 同音ひらがな優先（HomophoneHiragana）をダンプの cands.tsv.rerank 上で模擬し、閾値（環境変数 THS、既定 0.25,0.5,1,2）ごとに exact・誤漢字・かな化・区切り・直し/壊しを数える。SHOW=N で例。判定は ev3.py（repo 外、sys.path）。Kotlin 実装と同じ LCS 差分。"""
import sys, os, difflib, re, collections
sys.path.insert(0, '/workspace/work/necookey-overnight-1209/tools')
from ev3 import load_meta, final_tops, judge, nfkc, HASKAN, KANA
HIRA = re.compile(r'^[ぁ-ゖー]+$')
def load(fn):
    c = collections.OrderedDict()
    for l in open(fn, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) < 9 or f[8] in ('', 'NaN'): continue
        segs = [tuple(s.split(':', 1)) for s in f[7].split('\x1f') if ':' in s]
        c.setdefault(f[0], []).append((f[2], float(f[8]), segs))
    return c
def seg_spans(segs):
    out = []; p = 0
    for r, s in segs: out.append((p, p + len(s), r, s)); p += len(s)
    return out
def lcs_ops(a, b):
    """Kotlin と同じ LCS 差分: 一致しない連続区間 (i1,i2,j1,j2) の列"""
    n, m = len(a), len(b); L = [[0] * (m + 1) for _ in range(n + 1)]
    for i in range(n - 1, -1, -1):
        for j in range(m - 1, -1, -1):
            L[i][j] = L[i + 1][j + 1] + 1 if a[i] == b[j] else max(L[i + 1][j], L[i][j + 1])
    ops = []; i = j = 0; si = sj = -1
    while i < n or j < m:
        if i < n and j < m and a[i] == b[j]:
            if si >= 0: ops.append(('x', si, i, sj, j)); si = -1
            i += 1; j += 1
        else:
            if si < 0: si, sj = i, j
            if j >= m or (i < n and L[i + 1][j] >= L[i][j + 1]): i += 1
            else: j += 1
    if si >= 0: ops.append(('x', si, i, sj, j))
    return ops
HK = re.compile(r'[\u4e00-\u9fff々〆ヶ]')
def kanji_diff(a, b):
    """a と b の差がすべて 漢字↔漢字 の差し替えなら a 側の差の区間を返す"""
    ops = lcs_ops(a, b)
    if not ops: return None
    for op, i1, i2, j1, j2 in ops:
        if not (HK.search(a[i1:i2]) and HK.search(b[j1:j2])): return None
    return [(i1, i2) for _, i1, i2, _, _ in ops]
def decide(cands, th):
    """返り値: 新しい 1 位（変えないなら None）"""
    top, ts, segs = cands[0]
    if not HK.search(top): return None
    sp = seg_spans(segs)
    if not sp or sp[-1][1] != len(top): return None
    for s, sc, _ in cands[1:]:
        if ts - sc >= th: break
        d = kanji_diff(top, s)
        if not d: continue
        # top の差の区間を覆う語を読みに置き換えた文
        cover = [x for x in sp if any(x[0] < i2 and i1 < x[1] for i1, i2 in d)]
        if not all(HIRA.match(r) for _, _, r, _ in cover): return None
        out = ''; p = 0
        for a, b, r, sf in cover: out += top[p:a] + r; p = b
        out += top[p:]
        names = {x[0] for x in cands}
        if out in names: return out
        return None
    return None
def kanaka(o, exp):
    """正解が漢字の所がひらがなで出た"""
    for e in exp:
        if nfkc(o) == nfkc(e): return False
    e = exp[0]; a, b = nfkc(o), nfkc(e)
    for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, a, b, autojunk=False).get_opcodes():
        if op != 'equal' and a[i1:i2] and KANA.match(a[i1:i2]) and HASKAN.search(b[j1:j2]): return True
    return False
def run(d, sf, cat, ths):
    meta = load_meta(sf); base = final_tops(d, 'classical'); cs = load(d + '/cands.tsv.rerank')
    if cat: cats = {l.split('\t')[0]: l.split('\t')[1] for l in open(sf, encoding='utf-8') if '\t' in l}; meta = {i: m for i, m in meta.items() if cats.get(i) == cat}
    ids = [i for i in meta if i in base]
    res = {}
    for th in [0] + ths:
        st = collections.Counter(); fx = []; br = []; ch = []
        for i in ids:
            o0 = base[i]; o = o0
            if th and i in cs:
                n = decide(cs[i], th)
                if n: o = n
            j = judge(o, meta[i]['exp']); j0 = judge(o0, meta[i]['exp'])
            st['exact'] += j['exact']; st['wk'] += not j['lenient']; st['odd'] += j['odd']; st['kana'] += kanaka(o, meta[i]['exp'])
            if o != o0:
                ch.append(i)
                if j['exact'] and not j0['exact']: fx.append((i, o0, o))
                if j0['exact'] and not j['exact']: br.append((i, o0, o))
        res[th] = (st, fx, br, ch)
    return len(ids), res
if __name__ == '__main__':
    d, sf = sys.argv[1], sys.argv[2]; cat = sys.argv[3] if len(sys.argv) > 3 and sys.argv[3] != '-' else None
    ths = [float(x) for x in os.environ.get('THS', '0.25,0.5,1,2').split(',')]
    show = int(os.environ.get('SHOW', '0'))
    n, res = run(d, sf, cat, ths)
    for th, (st, fx, br, ch) in res.items():
        print('%s n=%d th=%-4s exact %d 誤漢字 %d かな化 %d 区切り %d 変化 %d 直し(exact) %d 壊し(exact) %d' % (os.path.basename(d), n, th, st['exact'], st['wk'], st['kana'], st['odd'], len(ch), len(fx), len(br)))
        if show and th:
            for x in fx[:show]: print('   直', *x)
            for x in br[:show]: print('   壊', *x)
