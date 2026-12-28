import csv, difflib, collections, unicodedata
def nfkc(s): return unicodedata.normalize('NFKC',s)
rows=list(csv.DictReader(open('/home/hatch/workspace/tools/eval-out6/minimal_pairs_tune.tsv',encoding='utf-8'),delimiter='\t'))
main=[r for r in rows if r['subtype']!='notation']
def load_s9(name):
    d={}
    for line in open(f'/home/hatch/workspace/tools/eval-out8/s9_{name}.out.tsv',encoding='utf-8'):
        f=line.rstrip('\n').split('\t'); d[f[0]]=dict(out=f[1],margin=float(f[2]),spans=f[3] if len(f)>3 else '')
    return d
stages={}
for line in open('/home/hatch/workspace/tools/eval-out6/mp_tune_base.stages.tsv',encoding='utf-8'):
    f=line.rstrip('\n').split('\t')
    if f[0]=='id': names=f[2:]; continue
    stages[f[0]]=dict(zip(names,f[2:]))
pool={}
for line in open('/home/hatch/workspace/tools/eval-out6/mp_tune_base.pool.tsv',encoding='utf-8'):
    f=line.rstrip('\n').split('\t')
    if len(f)>=7 and f[0]!='id': pool[f[0]]=f[6]

def side(out,r):
    exp=r['expected'].split('|'); riv=r['rivals'].split('|') if r['rivals'] else []
    if nfkc(out) in {nfkc(x) for x in exp}: return 'correct'
    if nfkc(out) in {nfkc(x) for x in riv}: return 'rival'
    se=max(difflib.SequenceMatcher(None,nfkc(out),nfkc(x)).ratio() for x in exp)
    sr=max([difflib.SequenceMatcher(None,nfkc(out),nfkc(x)).ratio() for x in riv],default=0)
    if se>sr: return 'correct-ish'
    if sr>se: return 'rival-ish'
    return 'other'

def report(label,getout):
    res={r['id']:side(getout(r),r) for r in main}
    pairs=collections.defaultdict(list)
    for r in main: pairs[r['pair_id']].append(res[r['id']])
    both=sum(1 for v in pairs.values() if all(x in('correct','correct-ish') for x in v))
    strict=sum(1 for r in main if nfkc(getout(r)) in {nfkc(x) for x in r['expected'].split('|')})
    cnt=collections.Counter(res.values())
    byk={}
    for k in ('screen','left','intra'):
        sub=[r for r in main if r['kind']==k]
        pp=collections.defaultdict(list)
        for r in sub: pp[r['pair_id']].append(res[r['id']])
        byk[k]=(sum(1 for v in pp.values() if all(x in('correct','correct-ish') for x in v)),len(pp),
                sum(1 for r in sub if res[r['id']] in('correct','correct-ish')),len(sub))
    print(f"{label}: strict {strict}/{len(main)} side-correct {cnt['correct']+cnt['correct-ish']}/{len(main)} "
          f"rival {cnt['rival']+cnt['rival-ish']} other {cnt['other']} pair-both {both}/{len(pairs)}")
    for k,v in byk.items(): print(f"  {k}: pair {v[0]}/{v[1]} item {v[2]}/{v[3]}")
    return res

res={}
res['classical']=report('classical-final',lambda r:pool[r['id']])
res['h57']=report('h57-sumirelm',lambda r:stages[r['id']]['sumirelm'])
for name in ('none','left','ctx'):
    d=load_s9(name); res['s9_'+name]=report('s9-'+name,lambda r,d=d:d[r['id']]['out'])

# disagreement S9ctx vs classical
d=load_s9('ctx')
dis=[r for r in main if nfkc(d[r['id']]['out'])!=nfkc(pool[r['id']])]
def ok(x): return x in('correct','correct-ish')
s9win=sum(1 for r in dis if ok(res['s9_ctx'][r['id']]) and not ok(res['classical'][r['id']]))
clwin=sum(1 for r in dis if ok(res['classical'][r['id']]) and not ok(res['s9_ctx'][r['id']]))
bothok=sum(1 for r in dis if ok(res['classical'][r['id']]) and ok(res['s9_ctx'][r['id']]))
neither=len(dis)-s9win-clwin-bothok
print(f"\ndisagree {len(dis)}/{len(main)}: s9-only-correct {s9win} classical-only {clwin} both {bothok} neither {neither}")
dec=s9win+clwin
print(f"decisive disagreement s9 win rate {s9win}/{dec} = {s9win/dec:.1%} (breakeven 66.7%)")
for th in (0,100,300,500,1000,2000):
    sub=[r for r in dis if d[r['id']]['margin']>=th]
    w=sum(1 for r in sub if ok(res['s9_ctx'][r['id']]) and not ok(res['classical'][r['id']]))
    l=sum(1 for r in sub if ok(res['classical'][r['id']]) and not ok(res['s9_ctx'][r['id']]))
    print(f"  margin>={th}: n={len(sub)} s9win={w} clwin={l} rate={w/(w+l):.1%}" if w+l else f"  margin>={th}: n={len(sub)}")
# oracle union
uni=sum(1 for r in main if ok(res['s9_ctx'][r['id']]) or ok(res['classical'][r['id']]))
print(f"oracle union item {uni}/{len(main)}")
