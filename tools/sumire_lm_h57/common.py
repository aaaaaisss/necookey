"""common.py: 評価セットの汚染除け（6 字以上の節を含む文を落とす、casual-corpus/tools/clean.py と同じ規則）と、
学習対（disc-train/pairs/tr*.tsv）の文そのものを数えから外すための集合。"""
import glob, re, unicodedata, hashlib, os, pickle
import ahocorasick
JP = re.compile(r'[ぁ-ゖァ-ヺ一-龠々]')
SETFILES = (glob.glob('/workspace/work/necookey-overnight-1209/sets/*.tsv') + glob.glob('/workspace/work/nk-corr-eval/sets/*.tsv')
            + ['/workspace/work/bigval/big.tsv', '/workspace/work/dictadd/probe.tsv', '/workspace/work/ime/data/ajimee.tsv',
               '/workspace/work/ime/daily/daily.tsv']
            + glob.glob('/workspace/work/nk-merge/tools/sumire_lm/regress_*.tsv'))
H57 = '/workspace/work/h57'

def nf(s): return unicodedata.normalize('NFKC', s)

def patterns():
    pats = set()
    for fn in SETFILES:
        if not os.path.exists(fn): continue
        for l in open(fn, encoding='utf-8', errors='ignore'):
            if l.startswith('#'): continue
            for fld in l.rstrip('\n').split('\t')[2:]:
                for g in fld.split('|'):
                    g = nf(g).strip()
                    for part in re.split(r'[、。！？!?,\s「」（）()]', g):
                        if len(part) >= 6 and JP.search(part): pats.add(part)
    return pats

def automaton():
    A = ahocorasick.Automaton()
    for p in patterns(): A.add_word(p, 1)
    A.make_automaton(); return A

def hit(A, s):
    return next(A.iter(s), None) is not None

def h8(s):
    return int(hashlib.md5(nf(s).strip().encode('utf-8')).hexdigest()[:16], 16)

def train_pair_hashes():
    """重みの学習に使う文（tr00..tr14 の正解）は LM の数えに入れない（学習データで LM が答えを知っていると重みが LM を信じすぎる）。"""
    fn = H57 + '/trpairs.pkl'
    if os.path.exists(fn): return pickle.load(open(fn, 'rb'))
    S = set()
    for f in glob.glob('/workspace/work/disc-train/pairs/tr*.tsv'):
        for l in open(f, encoding='utf-8'):
            x = l.rstrip('\n').split('\t')
            if len(x) >= 5:
                for g in x[4].split('|'): S.add(h8(g))
    pickle.dump(S, open(fn, 'wb')); return S
