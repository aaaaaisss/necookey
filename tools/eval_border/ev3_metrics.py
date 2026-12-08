#!/usr/bin/env python3
"""ev3.py DUMPDIR [SETSDIR] [--rows OUT.tsv] [--src classical|lattice|hybrid|FILE-SUFFIX]
3 指標（2026-12-09）:
  exact   : NFKC・空白除去で正解のどれかと一致
  variant : exact ＋ 既知の表記揺れの組だけ許す（何/なに・来る/くる・事/こと・5/五 ...、カタカナ/ひらがな）
  lenient : 旧 lenient（差の片側がかなら許す）の穴を塞いだもの。
            出力=かな/正解=漢字 は許す（かなは誤変換ではない）。
            出力=漢字/正解=かな は「出力の漢字の読み == 正解のかな」かつ「出力の漢字の語が正解の形態素境界をまたがず、
            正解側の助詞・助動詞を飲み込まない」ときだけ許す（のうち→農地 は不可）。読み・境界は fugashi(unidic-lite)。
  oldlen  : 参考（ev2.py の lenient_eq そのまま）
classical = 並べ替え（.rerank、読み 2〜32 字でスコアつき）があればその 1 位、なければ実機上段（cands.tsv）の 1 位。"""
import sys, os, re, glob, difflib, unicodedata, collections, functools
import fugashi
TAG = fugashi.Tagger()
KANA = re.compile(r'^[ぁ-ゖァ-ヺー・]+$')
HASKAN = re.compile(r'[\u4e00-\u9fff々〆ヶ]')
nfkc = lambda s: re.sub(r'\s', '', unicodedata.normalize('NFKC', s))
def hira(s): return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)

def old_lenient(c, g):
    if c == g: return True
    c, g = nfkc(c), nfkc(g)
    for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, c, g, autojunk=False).get_opcodes():
        if op == 'equal': continue
        a, b = c[i1:i2], g[j1:j2]
        if hira(a) == hira(b): continue
        if (a and KANA.match(a)) or (b and KANA.match(b)): continue
        return False
    return True

@functools.lru_cache(maxsize=100000)
def morphs(s):
    """[(start, end, surface, hira_reading, pos1)]"""
    out = []; p = 0
    for w in TAG(s):
        sf = w.surface
        i = s.find(sf, p)
        if i < 0: i = p
        k = getattr(w.feature, 'kana', None) or sf
        if k == '*' or not k: k = sf
        out.append((i, i + len(sf), sf, hira(k), w.feature.pos1)); p = i + len(sf)
    return out

def reading_of(s, i1, i2):
    """出力 s の [i1,i2) を形態素単位に広げた区間とその読み・形態素"""
    ms = [m for m in morphs(s) if m[1] > i1 and m[0] < i2]
    if not ms: return i1, i2, hira(s[i1:i2]), []
    return ms[0][0], ms[-1][1], ''.join(m[3] for m in ms), ms

def kanji_ok(c, g, i1, i2, j1, j2):
    """出力の漢字 c[i1:i2] が正解のかな g[j1:j2] の正しい表記か"""
    # 出力側を形態素に広げ、同じだけ正解側も広げる（差の外側は両方同じ文字）
    I1, I2, rd, oms = reading_of(c, i1, i2)
    J1, J2 = j1 - (i1 - I1), j2 + (I2 - i2)
    if J1 < 0 or J2 > len(g): return False
    gb = g[J1:J2]
    if hira(gb) != rd:
        return False
    # 正解側の形態素境界（読みの位置で）。出力の漢字形態素が正解の形態素の途中で始まる/終わる、
    # または正解側の助詞・助動詞を飲み込むなら不可。
    gms = [m for m in morphs(g) if m[1] > J1 and m[0] < J2]
    gb_cuts = set(); gpos = []
    for m in gms:
        s0, e0 = max(m[0], J1) - J1, min(m[1], J2) - J1
        gb_cuts.add(s0); gb_cuts.add(e0); gpos.append((s0, e0, m[4]))
    # 出力の形態素の、gb 上の文字位置（読みとかなが一致しているので 1 対 1）
    pos = 0
    for m in oms:
        L = len(m[3]); s0, e0 = pos, pos + L; pos = e0
        if not HASKAN.search(m[2]): continue
        if s0 not in gb_cuts or e0 not in gb_cuts: return False
        for a, b, p1 in gpos:
            if a >= s0 and b <= e0 and (b - a) < (e0 - s0) and p1 in ('助詞', '助動詞'): return False
    return True

def lenient(c, g):
    c, g = nfkc(c), nfkc(g)
    if c == g: return True
    for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, c, g, autojunk=False).get_opcodes():
        if op == 'equal': continue
        a, b = c[i1:i2], g[j1:j2]
        if hira(a) == hira(b): continue
        if a and KANA.match(a) and not (b and KANA.match(b)): continue      # 出力かな／正解漢字
        if HASKAN.search(a) and kanji_ok(c, g, i1, i2, j1, j2): continue   # 出力漢字／正解かな（読み・境界つき）
        if a == '' and b and KANA.match(b): return False
        return False
    return True

# 既知の表記揺れ（漢字 ↔ かな）。語幹だけ（活用語尾は両方同じ文字で差の外に出る）
VARIANT_KANA = {
    '何': {'なに', 'なん'}, '来': {'く', 'き', 'こ'}, '事': {'こと'}, '時': {'とき'}, '物': {'もの'}, '無': {'な'},
    '出来': {'でき'}, '下さ': {'くださ'}, '下': {'くだ'}, '行': {'い', 'ゆ'}, '見': {'み'}, '出': {'で'}, '前': {'まえ'},
    '為': {'ため'}, '所': {'ところ'}, '方': {'ほう', 'かた'}, '達': {'たち'}, '様': {'さま', 'よう'}, '位': {'くらい', 'ぐらい'},
    '程': {'ほど'}, '迄': {'まで'}, '頃': {'ころ', 'ごろ'}, '中': {'なか', 'じゅう'}, '良': {'よ', 'い'}, '色々': {'いろいろ'},
    '皆': {'みんな', 'みな'}, '今日': {'きょう'}, '明日': {'あした', 'あす'}, '昨日': {'きのう'}, '一緒': {'いっしょ'},
    '有': {'あ'}, '居': {'い'}, '貰': {'もら'}, '頂': {'いただ'}, '致': {'いた'}, '言': {'い'}, '分': {'わ'},
    '又': {'また'}, '更': {'さら'}, '既': {'すで'}, '殆': {'ほとん'}, '沢山': {'たくさん'}, '一番': {'いちばん'},
    '本当': {'ほんと', 'ほんとう'}, '全然': {'ぜんぜん'}, '多分': {'たぶん'}, '大丈夫': {'だいじょうぶ'}, '一寸': {'ちょっと'},
    '貴方': {'あなた'}, '私': {'わたし'}, '僕': {'ぼく'}, '俺': {'おれ'}, '其': {'そ'}, '此': {'こ'}, '彼': {'あ', 'かれ'},
    '取': {'と'}, '付': {'つ'}, '着': {'つ'}, '入': {'い', 'はい'}, '笑': {'わら'}, '頑張': {'がんば'}, '寝': {'ね'},
    '嬉': {'うれ'}, '他': {'ほか'}, '難': {'がた', 'にく'}, '如何': {'いかん', 'どう', 'いか'}, '良い': {'いい'}, '凄': {'すご'}, '可愛': {'かわい'}, '綺麗': {'きれい'}, '面白': {'おもしろ'}, '美味': {'おい'},
}
VARIANT_KANJI = [{'測', '量', '計'}, {'作', '造'}, {'聞', '聴'}, {'見', '観'}, {'付', '附'}, {'渡', '亘'},
                 {'1日', '一日'}]
KNUM = {'〇': 0, '零': 0, '一': 1, '二': 2, '三': 3, '四': 4, '五': 5, '六': 6, '七': 7, '八': 8, '九': 9}
KUNIT = {'十': 10, '百': 100, '千': 1000}
def knum_to_digits(s):
    def conv(m):
        t = m.group(0); total = 0; cur = None; big = 0
        if all(ch in KNUM for ch in t) and len(t) > 1:  # 二〇二六 型
            return ''.join(str(KNUM[ch]) for ch in t)
        for ch in t:
            if ch in KNUM: cur = KNUM[ch]
            elif ch in KUNIT: total += (cur if cur is not None else 1) * KUNIT[ch]; cur = None
            elif ch == '万': big += (total + (cur or 0)) * 10000; total = 0; cur = None
        return str(big + total + (cur or 0))
    return re.sub(r'[〇零一二三四五六七八九十百千万]+', conv, s)
def variant(c, g):
    c, g = nfkc(c), nfkc(g)
    if c == g: return True
    c2, g2 = nfkc(knum_to_digits(c)), nfkc(knum_to_digits(g))
    if c2 == g2: return True
    for op, i1, i2, j1, j2 in difflib.SequenceMatcher(None, c2, g2, autojunk=False).get_opcodes():
        if op == 'equal': continue
        a, b = c2[i1:i2], g2[j1:j2]
        if hira(a) == hira(b): continue
        if b in VARIANT_KANA.get(a, ()) or a in VARIANT_KANA.get(b, ()): continue
        if any(a in s and b in s for s in VARIANT_KANJI): continue
        return False
    return True

def load_meta(fn):
    m = collections.OrderedDict()
    for l in open(fn, encoding='utf-8'):
        if l.startswith('#'): continue
        f = l.rstrip('\n').split('\t')
        if len(f) >= 5 and f[3] and f[0] not in m: m[f[0]] = dict(rd=f[3], exp=[x for x in f[4].split('|') if x], ctx=f[2], scr=f[5] if len(f) > 5 else '')
    return m
def top_of(fn, scored=False):
    t = {}
    if not os.path.exists(fn): return t
    for l in open(fn, encoding='utf-8'):
        f = l.rstrip('\n').split('\t')
        if len(f) < 8 or f[0] in t: continue
        if f[1] != '0': continue
        if scored and (len(f) < 9 or f[8] in ('', 'NaN')): continue
        t[f[0]] = f[2]
    return t
def final_tops(d, src='classical'):
    dev = top_of(d + '/cands.tsv')
    if src == 'lattice': return dev
    if src == 'hybrid':
        out = dict(dev)
        if os.path.exists(d + '/cands.tsv.hybrid'):
            for l in open(d + '/cands.tsv.hybrid', encoding='utf-8'):
                f = l.rstrip('\n').split('\t'); out[f[0]] = f[1]
        return out
    if src != 'classical':
        out = dict(dev); out.update(top_of(d + '/cands.tsv.' + src)); return out
    rr = top_of(d + '/cands.tsv.rerank', scored=True)
    out = dict(dev); out.update(rr); return out

def judge(s, exp):
    return dict(exact=any(nfkc(s) == nfkc(e) for e in exp), variant=any(variant(s, e) for e in exp),
                lenient=any(lenient(s, e) or variant(s, e) for e in exp), oldlen=any(old_lenient(s, e) for e in exp)) if s else \
        dict(exact=False, variant=False, lenient=False, oldlen=False)

SETS = ['in', 'reg', 'dia', 'dev', 'ajimee']
GROUPS = [('in+reg+dia', ['in', 'reg', 'dia']), ('端末', ['dev']), ('AJIMEE', ['ajimee'])]
def evaluate(dump, setsdir, src='classical', sets=None):
    rows = collections.OrderedDict()
    for st in sets or SETS:
        mf = os.path.join(setsdir, st + '.tsv')
        if not os.path.exists(mf) or not os.path.isdir(os.path.join(dump, st)): continue
        meta = load_meta(mf); tops = final_tops(os.path.join(dump, st), src)
        for i, m in meta.items():
            s = tops.get(i, '')
            rows[(st, i)] = dict(set=st, id=i, rd=m['rd'], gold=m['exp'][0], top=s, **judge(s, m['exp']))
    return rows
def summary(rows, groups=GROUPS):
    out = []
    for gname, ss in groups:
        r = [v for v in rows.values() if v['set'] in ss]
        if not r: continue
        out.append('%-12s n=%3d exact %3d  variant %3d  lenient %3d  (old-lenient %3d)' % (
            gname, len(r), sum(v['exact'] for v in r), sum(v['variant'] for v in r), sum(v['lenient'] for v in r), sum(v['oldlen'] for v in r)))
    return '\n'.join(out)
def compare(a, b, metric):
    fx = [k for k in a if k in b and not a[k][metric] and b[k][metric]]
    br = [k for k in a if k in b and a[k][metric] and not b[k][metric]]
    return fx, br

if __name__ == '__main__':
    args = sys.argv[1:]
    src = 'classical'; rowsout = None
    if '--src' in args: i = args.index('--src'); src = args[i + 1]; del args[i:i + 2]
    if '--rows' in args: i = args.index('--rows'); rowsout = args[i + 1]; del args[i:i + 2]
    dump = args[0]; setsdir = args[1] if len(args) > 1 else '/workspace/work/necookey-overnight-1209/sets'
    rows = evaluate(dump, setsdir, src)
    print(summary(rows))
    if rowsout:
        with open(rowsout, 'w') as w:
            for v in rows.values():
                w.write('\t'.join([v['set'], v['id'], v['rd'], v['gold'], v['top']] + [str(int(v[k])) for k in ('exact', 'variant', 'lenient', 'oldlen')]) + '\n')
