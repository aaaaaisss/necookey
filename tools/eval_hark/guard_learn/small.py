import sys;sys.path.insert(0,'/workspace/work/guard1213')
from an import load; from learn import rows,fit,apply
S='/workspace/work/necookey-overnight-1209/sets'
sets=dict(corr='/workspace/work/nk-corr-eval/sets/corr.tsv',**{k:f'{S}/{k}.tsv' for k in ['in','reg','dia','dev']},screen=f'{S}/screen1209.tsv',names=f'{S}/screen_names.tsv',hai='/workspace/work/nk-port-eval/sets/hai.tsv')
Str,g=load('nk-port-eval/dump/gd12/g12','guard1213/g12.tsv'); Rtr=rows(Str,g)
for kp,th in ((2,.7),(4,.6),(4,.7)):
    w,mu,sd=fit(Rtr,kpen=kp); out=[]
    for k,f in sets.items():
        try:
            Sx,gx=load('nk-port-eval/dump/gd12/'+k,f); out.append(f'{k}:{apply(rows(Sx,gx),w,mu,sd,th)}')
        except Exception as e: out.append(f'{k}:ERR {e.__class__.__name__}')
    print(kp,th,' '.join(out))
