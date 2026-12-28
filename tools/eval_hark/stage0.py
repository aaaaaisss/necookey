#!/usr/bin/env python3
"""段階0検証（2026-12-27、最終案の穴2つ）:
1) h57区間分解の実績保持: h57文全体スコアを区間（辺）へ分解した近似が
   big 4,000の1位・exact・誤漢字・全部かな化をどれだけ保てるか。
   分解はCRFの辺重みに使える形のみ:
     M1 区間単独（表記+読みの単独重み）
     M2 M1+隣接対（隣り合う区間の対重み）
     M3 M2+1つ飛ばし対（距離2の対重み。半マルコフCRF隣接+1飛ばしで表現可能）
   h57スコアへのリッジ回帰蒸留、文単位5分割交差検証（学習文と評価文を分ける）。
   目標は文内中心化したh57スコア（文ごとの定数は順位に効かない）。
2) 離れた手がかり素性: dep_cue表（名詞→用言語幹PPMI）を使い、
   既存DependencyCue（名詞+格助詞→最初の用言だけ、差分が漢字↔漢字の候補対だけ）
   より強い形を試作する:
     V1 既存近似（名詞+格助詞→最初の用言、対の和）
     V2 遠距離全対（距離>=2の内容語対を両方向、区間ごとに最大値、合計キャップ）
     V3 V2+差分限定（全候補共通の区間を含む対を除く=証拠台帳: h57のspmi/frameと
        同じ証拠を二重に数えないための差分化。キャップ付き）
   h57スコアへ w*cue を足し、bigと最小対種intraで測る。
判定: exact/誤漢字(lenient不可)/全部かな化の生件数、直し/壊しと重み付き（壊し2倍）、
修正コスト（正解のh57順位2-5位=安い、6-50位=中、プール外=高い誤り件数）。
2次チェックは変更事例の目視分類を別途行う（本スクリプトは事例を出力する）。
入力: ~/workspace/tools/eval-out4/{big_score,mp_seed}.{scores,pool,stages}.tsv
"""
import sys, os, re, collections, unicodedata
import numpy as np
from scipy import sparse
from scipy.sparse.linalg import lsqr
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import lenient_eq, nfkc

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')

def load_set(path):
    gold = {}
    for line in open(path, encoding='utf-8'):
        if line.startswith('#'): continue
        c = line.rstrip('\n').split('\t')
        if len(c) < 5: continue
        gold[c[0]] = [g for g in c[4].split('|') if g and g != '-']
    return gold

def load_dump(prefix):
    cands = collections.defaultdict(list)  # id -> [(idx,string,score,tokens,readings)]
    for line in open(f'{TOOLS}/eval-out4/{prefix}.scores.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        if len(c) < 6 or c[0] == 'id': continue
        cands[c[0]].append((int(c[1]), c[2], float(c[3]), c[4].split('/'), c[5].split('/')))
    for v in cands.values(): v.sort()
    pool = {}
    for line in open(f'{TOOLS}/eval-out4/{prefix}.pool.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        if len(c) < 7 or c[0] == 'id': continue
        pool[c[0]] = dict(cat=c[1], poolRank=int(c[3]), final=c[6])
    stages = {}
    with open(f'{TOOLS}/eval-out4/{prefix}.stages.tsv', encoding='utf-8') as f:
        head = f.readline().rstrip('\n').split('\t')
        for line in f:
            c = line.rstrip('\n').split('\t')
            stages[c[0]] = dict(zip(head, c))
    return cands, pool, stages

def is_exact(s, exp): return s in exp or nfkc(s) in {nfkc(x) for x in exp}
def is_lenient(s, exp): return any(lenient_eq(s, x) for x in exp)
def all_kana_escape(s, exp):
    if is_exact(s, exp) or not any(KANJI.search(x) for x in exp): return False
    core = re.sub(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]', '', nfkc(s))
    return bool(core) and not KANJI.search(core)

def evaluate(ids, top_of, gold, cands, pool):
    """top_of(id)->1位文字列。exact/誤漢字/全部かな化/高い誤り（正解プール外で誤り）を数える。"""
    ex = err = ak = high = 0
    for i in ids:
        s = top_of(i); exp = gold[i]
        if is_exact(s, exp): ex += 1
        elif not is_lenient(s, exp):
            err += 1
            if pool[i]['poolRank'] < 0: high += 1
        if all_kana_escape(s, exp): ak += 1
    return dict(exact=ex, err=err, allkana=ak, high=high)

def fixbreak(ids, base_of, new_of, gold):
    fix = brk = 0; cases = []
    for i in ids:
        b, n, exp = base_of(i), new_of(i), gold[i]
        if b == n: continue
        bok, nok = is_lenient(b, exp), is_lenient(n, exp)
        if nok and not bok: fix += 1; cases.append(('+', i, b, n, exp[0]))
        elif bok and not nok: brk += 1; cases.append(('-', i, b, n, exp[0]))
    return fix, brk, cases

# ---------- 1) h57区間分解 ----------
# h57は線形モデル: score = sum_k w_k*(f_k-mu_k)/sd_k。
# 特徴量の多くは位置・区間・対への和に分解できる:
#   分解可(和): *lp{cap}/*_hit*/*_oov (位置ごとのlogp・ヒット数の和),
#     rs_sum/rs_kana/rs_oov (区間ごとの和), fr_lc/fr_pmi/fr_hit (対ごとの和),
#     sp_sum (差分内容語ごとの最大PMIの和。区間単独素性として近似可),
#     ntok/nch/nkan/nkata/nhira (区間ごとの数え上げ)
#   分解不可(全体): cost/dcost/lrank (候補全体・順位), rs_min/sp_max (最小・最大),
#     fr_n/sp_n (対の個数。ただし対ごとの定数として分解は可能)
# 変種: D1=分解不可のうち順位・相対コストだけ除く / D2=和に分解できるものだけ /
#       D3=D2+cost(ラティスコストは区間コストの和なので辺重みにできる)
NONDECOMP = {'cost', 'dcost', 'lrank', 'rs_min', 'sp_max'}
def load_model():
    m = {}
    for line in open(f'{TOOLS}/tables/h57/model.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        if len(c) >= 4: m[c[0]] = (float(c[1]), float(c[2]), float(c[3]))
    return m

def load_feats(prefix):
    out = {}
    for line in open(f'{TOOLS}/eval-out4/{prefix}.feats.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        if len(c) < 4 or c[0] == 'id': continue
        fm = {}
        for kv in c[3].split(' '):
            if '=' in kv:
                k, v = kv.split('=', 1); fm[k] = float(v)
        out[(c[0], int(c[1]))] = fm
    return out

def decomp_scores(feats, model, variant):
    drop = {'D1': {'dcost', 'lrank'},
            'D2': NONDECOMP | {'fr_n', 'sp_n'},
            'D3': (NONDECOMP | {'fr_n', 'sp_n'}) - {'cost'},
            # D4: cost/dcostは区間コストの和（dcostは定数差）なので辺重みにできる。残す。
            'D4': {'lrank', 'rs_min', 'sp_max', 'fr_n', 'sp_n'},
            # D5: D4+fr_n/sp_nも対ごとの定数として分解可なので残す
            'D5': {'lrank', 'rs_min', 'sp_max'}}[variant]
    out = {}
    for key, fm in feats.items():
        out[key] = sum(w * ((fm.get(k, 0.0) - mu) / sd)
                       for k, (mu, sd, w) in model.items() if k not in drop)
    return out

# ---------- 2) 離れた手がかり素性 ----------
def load_dep():
    dep = {}
    nouns = set()
    for line in open(f'{REPO}/app/src/rerank-src/dep_cue/dep_cue.tsv', encoding='utf-8'):
        if line.startswith('#'): continue
        c = line.rstrip('\n').split('\t')
        if len(c) < 3: continue
        dep[(c[0], c[1])] = int(c[2]) / 16.0
        nouns.add(c[0])
    return dep, nouns

PART = {'が', 'を', 'に', 'で', 'と', 'へ', 'から', 'は', 'も'}
def stem(s):
    idx = [j for j, ch in enumerate(s) if KANJI.match(ch)]
    return s[:idx[-1] + 1] if idx else None

def cue_v1(tokens, dep, nouns):
    total = 0.0
    for j in range(len(tokens) - 1):
        if tokens[j + 1] not in PART or tokens[j] not in nouns: continue
        for k in range(j + 2, min(len(tokens), j + 14)):
            st = stem(tokens[k])
            if st is None: continue
            total += dep.get((tokens[j], st), 0.0)
            break
    return total

def cue_v2(tokens, dep, cap=6.0, common=None):
    # 距離>=2の内容語対を両方向。区間ごとに最大の対だけ数え（同じ区間の多重数え防止）、合計キャップ。
    content = [(j, t) for j, t in enumerate(tokens) if KANJI.search(t)]
    best = collections.defaultdict(float)
    for a in range(len(content)):
        for b in range(len(content)):
            if a == b: continue
            ja, ta = content[a]; jb, tb = content[b]
            if abs(ja - jb) < 2: continue
            if common is not None and (ta in common or tb in common): continue
            st = stem(tb)
            if st is None: continue
            v = dep.get((ta, st), 0.0)
            if v > best[ja]: best[ja] = v
    return min(cap, sum(best.values()))

def main():
    gold = load_set(f'{REPO}/tools/eval_hark/sets/big.tsv')
    cands, pool, stages = load_dump('big_score')
    ids = [i for i in gold if i in cands and i in pool]
    print(f'big ids={len(ids)}')
    h57_top = lambda i: max(cands[i], key=lambda c: (c[2], -c[0]))[1]
    final_top = lambda i: pool[i]['final']
    print('現行final ', evaluate(ids, final_top, gold, cands, pool))
    print('h57単独   ', evaluate(ids, h57_top, gold, cands, pool),
          'finalとの1位一致', sum(h57_top(i) == final_top(i) for i in ids))

    print('\n== 1) h57区間分解（特徴量の和への分解、非分解成分の除去） ==')
    model = load_model(); feats = load_feats('stage0big')
    print(f'特徴量ダンプ {len(feats)}候補 model{len(model)}特徴')
    for variant in ('D1', 'D2', 'D3', 'D4', 'D5'):
        pred = decomp_scores(feats, model, variant)
        top = lambda i, p=pred: max(cands[i], key=lambda c: (p.get((i, c[0]), -1e18), -c[0]))[1]
        ev = evaluate(ids, top, gold, cands, pool)
        agree_h = sum(top(i) == h57_top(i) for i in ids)
        agree_f = sum(top(i) == final_top(i) for i in ids)
        fix, brk, _ = fixbreak(ids, h57_top, top, gold)
        print(f'{variant}: {ev} 1位一致 h57比{agree_h} ({agree_h/len(ids):.1%}) final比{agree_f} ({agree_f/len(ids):.1%}) '
              f'h57比 直し{fix}/壊し{brk} 重み付き{fix-2*brk}')
    # 非分解成分を1つずつ除いたときの寄与
    for drop1 in sorted(NONDECOMP | {'fr_n', 'sp_n'}):
        pred = {key: sum(w * ((fm.get(k, 0.0) - mu) / sd)
                          for k, (mu, sd, w) in model.items() if k != drop1)
                for key, fm in feats.items()}
        top = lambda i, p=pred: max(cands[i], key=lambda c: (p.get((i, c[0]), -1e18), -c[0]))[1]
        ev = evaluate(ids, top, gold, cands, pool)
        print(f'  除去 {drop1}: exact{ev["exact"]} 誤{ev["err"]} 1位一致h57比{sum(top(i)==h57_top(i) for i in ids)}')

    print('\n== 2) 離れた手がかり素性 ==')
    dep, nouns = load_dep()
    print(f'dep表 {len(dep)}組 名詞{len(nouns)}')
    def cue_scores(cands_, ids_, variant):
        out = {}
        for i in ids_:
            cs = cands_[i]
            common = set.intersection(*[set(c[3]) for c in cs]) if cs else set()
            for idx, s, sc, toks, reads in cs:
                if variant == 1: v = cue_v1(toks, dep, nouns)
                elif variant == 2: v = cue_v2(toks, dep)
                else: v = cue_v2(toks, dep, common=common)
                out[(i, idx)] = v
        return out
    for variant in (1, 2, 3):
        cue = cue_scores(cands, ids, variant)
        nz = sum(1 for v in cue.values() if v > 0)
        for w in (0.1, 0.25, 0.5, 1.0):
            top = lambda i, w=w, cue=cue: max(cands[i], key=lambda c: (c[2] + w * cue[(i, c[0])], -c[0]))[1]
            ev = evaluate(ids, top, gold, cands, pool)
            fix, brk, _ = fixbreak(ids, h57_top, top, gold)
            print(f'V{variant} w={w}: {ev} h57比 直し{fix}/壊し{brk} 重み付き{fix-2*brk} (cue非零候補{nz})')
    # 最良候補の事例（2次チェック用）
    cue = cue_scores(cands, ids, 3)
    for w in (0.25, 0.5):
        top = lambda i, w=w: max(cands[i], key=lambda c: (c[2] + w * cue[(i, c[0])], -c[0]))[1]
        fix, brk, cases = fixbreak(ids, h57_top, top, gold)
        print(f'\nV3 w={w} 変更事例 直し{fix} 壊し{brk}')
        for sign, i, b, n, g in cases[:40]:
            print(f'  {sign} {i} h57={b} -> {n} (gold={g})')

    # 最小対種 intra
    mpgold = load_set(f'{REPO}/tools/eval_hark/sets/minimal_pairs_seed.tsv')
    mpc, mpp, mps = load_dump('mp_seed')
    intra = [i for i in mpgold if i.startswith('mp-intra') and i in mpc]
    print(f'\n最小対intra {len(intra)}件')
    mh = lambda i: max(mpc[i], key=lambda c: (c[2], -c[0]))[1]
    print(' h57単独 正解', sum(is_exact(mh(i), mpgold[i]) for i in intra),
          '現行final 正解', sum(is_exact(mpp[i]['final'], mpgold[i]) for i in intra))
    for variant in (1, 2, 3):
        cue = cue_scores(mpc, intra, variant)
        for w in (0.25, 0.5, 1.0, 2.0):
            top = lambda i, w=w, cue=cue: max(mpc[i], key=lambda c: (c[2] + w * cue[(i, c[0])], -c[0]))[1]
            ok = sum(is_exact(top(i), mpgold[i]) for i in intra)
            ch = [(i, mh(i), top(i), mpgold[i][0]) for i in intra if top(i) != mh(i)]
            print(f' V{variant} w={w}: 正解{ok}/{len(intra)} 変更{ch}')

if __name__ == '__main__':
    main()
