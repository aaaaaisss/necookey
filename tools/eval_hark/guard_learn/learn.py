import sys,re,numpy as np
sys.path.insert(0,'/workspace/work/guard1213'); from an import load,nf
KAT=re.compile(r'[ァ-ヺ]');KAN=re.compile(r'[一-龠々]');HIR=re.compile(r'[ぁ-ゖ]')
def fold(s): return ''.join(chr(ord(c)-0x60) if 'ァ'<=c<='ヶ' else c for c in s)
def rows(S,gold):
    R=[]
    for i,cs in S.items():
        g=gold.get(i,[])
        f=min(cs,key=lambda c:c['r']); a=max(cs,key=lambda c:(c['sc'],-c['k']))
        if f['k']==a['k']: continue
        segf=[len(x) for x in f['y']]; sega=[len(x) for x in a['y']]
        x=[a['sc']-f['sc'], f['k']==0, a['k']==0,
           len(KAT.findall(a['s']))-len(KAT.findall(f['s'])),
           len(KAN.findall(a['s']))-len(KAN.findall(f['s'])),
           len(HIR.findall(a['s']))-len(HIR.findall(f['s'])),
           segf!=sega, fold(a['s'])==fold(f['s']), min(a['k'],9)/9, len(a['s'])/20]
        R.append((i,np.array(x,float),nf(a['s']) in g,nf(f['s']) in g,a['s'],f['s'],len(KAT.findall(a['s']))>len(KAT.findall(f['s']))))
    return R
FN=['dsc','f_lat','a_lat','dkat','dkan','dhir','seg','katfold','arank','len']
def fit(R,lam=1.0,kpen=2.0):
    X=np.array([r[1] for r in R]); y=np.array([r[2] and not r[3] for r in R],float)
    use=np.array([r[2]!=r[3] for r in R])
    w8=np.where(np.array([r[6] for r in R])&(y==0),kpen,1.0)
    X=X[use];y=y[use];w8=w8[use]
    mu=X.mean(0);sd=X.std(0)+1e-6;Z=np.c_[(X-mu)/sd,np.ones(len(X))]
    w=np.zeros(Z.shape[1])
    for _ in range(3000):
        p=1/(1+np.exp(-Z@w)); w-=0.1*(Z.T@((p-y)*w8)/len(y)+lam*np.r_[w[:-1],0]/len(y))
    return w,mu,sd
def apply(R,w,mu,sd,th):
    fx=br=bk=0
    for r in R:
        z=np.r_[(r[1]-mu)/sd,1]
        if 1/(1+np.exp(-z@w))>th:
            if r[2] and not r[3]: fx+=1
            if r[3] and not r[2]:
                br+=1; bk+=r[6]
    return fx,br,bk
if __name__=='__main__':
    Str,gtr=load(sys.argv[1],sys.argv[2]); Ste,gte=load(sys.argv[3],sys.argv[4])
    Rtr=rows(Str,gtr); Rte=rows(Ste,gte)
    print('train overrides',len(Rtr),'test',len(Rte))
    print('train upper fx/br',sum(r[2] and not r[3] for r in Rtr),sum(r[3] and not r[2] for r in Rtr))
    for kpen in (1,2,4):
        w,mu,sd=fit(Rtr,kpen=kpen)
        print('kpen',kpen,' '.join(f'{n}={v:+.2f}' for n,v in zip(FN+['b'],w)))
        for th in (0.5,0.6,0.7,0.8):
            print('  th',th,'train fx/br/katabr',apply(Rtr,w,mu,sd,th),'TEST',apply(Rte,w,mu,sd,th))
