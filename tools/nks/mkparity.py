"""mkparity.py OUT: parity fixture (big/pairs rows only) for NkScoreParityTest: rd, classical surfaces (top-12), python forced scores, python reranked order."""
import sys, json, math, unicodedata, re
sys.path.insert(0, '/workspace/work/nk-dia/h1217'); from nks import Scorer, z
W = json.load(open('/workspace/work/nk-dia/h1217/w_rr.json'))
nf = lambda s: re.sub(r'\s', '', unicodedata.normalize('NFKC', s))
sc = Scorer('/workspace/work/nk-dia/h1217/model'); out = open(sys.argv[1], 'w', encoding='utf-8'); n = 0
for i, l in enumerate(open('/workspace/work/nk-dia/h1216/free/cands.jsonl')):
    x = json.loads(l)
    if x['set'] not in ('big', 'pairs') or i % 37: continue
    S = [c['s'] for c in sorted([c for c in x['c'] if c['cr'] < 99], key=lambda c: c['cr'])][:12]
    E = sc.edges(x['rd']); seen = set(); idx = []; my = []
    for p, s in enumerate(S):
        if nf(s) in seen: continue
        seen.add(nf(s)); idx.append(p); my.append(sc.score(x['rd'], z(s), E))
    mys = [m for m in my if m is not None]; mx = max(mys) if mys else 0
    fu = []
    for m, c in zip(my, idx):
        g = (m - mx) if m is not None else -30.0
        f = [g, 1.0 if m is None else 0.0, 1.0 if c == 0 else 0.0, math.log1p(c), 1.0 if c == 1 else 0.0, max(g, -10.0)]
        fu.append(sum(a * b for a, b in zip(W, f)))
    rk = [idx[q] for q in sorted(range(len(idx)), key=lambda q: (-fu[q], idx[q]))]
    order = rk + [p for p in range(len(S)) if p not in set(rk)]
    myall = ['None'] * len(S)
    for p, m in zip(idx, my): myall[p] = 'None' if m is None else repr(float(m))
    out.write('\t'.join([x['rd'], '\x1f'.join(S), '\x1f'.join(myall), ','.join(map(str, order))]) + '\n'); n += 1
print(n)
