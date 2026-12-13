import sys,re,unicodedata,collections
nf=lambda s:re.sub(r'\s','',unicodedata.normalize('NFKC',s))
def load(dump,setf):
    gold={}
    for l in open(setf,encoding='utf-8'):
        c=l.rstrip('\n').split('\t'); gold[c[0]]=[nf(x) for x in c[4].split('|')]
    S=collections.defaultdict(list)
    for l in open(dump+'/cands.tsv.feat',encoding='utf-8'):
        c=l.rstrip('\n').split('\t')
        S[c[0]].append(dict(k=int(c[1]),r=int(c[2]),s=c[3],t=c[4].split('|'),y=c[5].split('|'),sc=float(c[6])))
    return S,gold
if __name__=='__main__':
    S,gold=load(sys.argv[1],sys.argv[2])
    n=fin=am=ch=0;fx=br=0
    for i,cs in S.items():
        g=gold.get(i,[]);n+=1
        f=min(cs,key=lambda c:c['r']); a=max(cs,key=lambda c:(c['sc'],-c['k']))
        fo=nf(f['s']) in g; ao=nf(a['s']) in g
        fin+=fo; am+=ao
        if f['k']!=a['k']:
            ch+=1; fx+=fo and not ao; br+=ao and not fo
    print('n',n,'final',fin,'argmax',am,'guard-changed',ch,'guard fixes',fx,'guard breaks',br)
