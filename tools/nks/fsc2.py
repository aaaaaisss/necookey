"""fsc2.py OUT SH NS: forced score (nks, exported pruned model) of classical top-12 for eval rows + tr even rows."""
import sys, json
sys.path.insert(0, '/workspace/work/nk-dia/h1217'); sys.path.insert(0, '/workspace/work/nk-lean/tools/eval_border')
from ev3_metrics import variant, nfkc
from nks import Scorer, z
OUT, SH, NS = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
items = [json.loads(l) for l in open('/workspace/work/nk-dia/h1216/free/cands.jsonl')]
items += [json.loads(l) for i, l in enumerate(open('/workspace/work/nk-dia/h1216/free/tr/cands.jsonl')) if i % 2 == 0]
sc = Scorer('/workspace/work/nk-dia/h1217/model'); fo = open(f'{OUT}.{SH}.jsonl', 'w')
for n, x in enumerate(items):
    if n % NS != SH: continue
    for m in (sc.lm, sc.lm2, sc.lmc):
        if len(m.cache) > 2_000_000: m.cache.clear()
    E = sc.edges(x['rd']); out = []
    for c in sorted([c for c in x['c'] if c['cr'] < 99], key=lambda c: c['cr'])[:12]:
        t = z(c['s']); my = sc.score(x['rd'], t, E)
        ok = int(any(nfkc(c['s']) == nfkc(g) or variant(c['s'], g) for g in x['exp']))
        out.append(dict(s=t, orig=c['s'], my=(round(my, 4) if my is not None else None), cr=c['cr'], ok=ok))
    fo.write(json.dumps(dict(set=x['set'], id=x['id'], c=out), ensure_ascii=False) + '\n'); fo.flush()
print('done', file=sys.stderr)
