#!/usr/bin/env python3
"""先生スコア自体の改善で正解経路順位を上げる影評価（2026-12-28、担当A）。

既定挙動は変えない。報告用80対は使わない。個人ログは使わない。
再推論なし（Exner latfbキャッシュ再利用、load_data 経由）。

背景: big4000 古典 exact2519/高い90/全部かな60、mp対両側19/126。
辺offset（構造化パーセプトロン epochs2 lr0.05、edge_phi素性、
coef-0.157で学習、OOF）は先生文全体 big exact1070->1489、
coef-0.30で1668->1709、mp対両側66->68。高い90中56件は
「正解経路はあるが候補に無い」ため、先生スコアで正解経路自体の
順位を上げる余地を測る。

比較案（いずれも 5-fold OOF、foldは既存 offset と同じ seed0、
学習は big+mp 合算・fold内のみ、評価は先生文全体の素の経路）:
 A. 強さ/係数: epochs/lr 変更、offset倍率 alpha、coef 掃引（再学習なし）
 B. 素性拡張 rich: 位置・古典経路一致/境界・seg rank/source・コスト帯・
    Exnerスコア帯・表記/読み長比・表記パターン・表記/読み affix・
    前後読み文字・画面表記一致。さらに辺 identity (読み,表記) 対を追加。
    ablation: 古典/seg素性なし・古典/seg素性のみ・古典素性を文脈有無で
    分離・mp学習重みx8（richのbig大勝ち/mp崩れの帰属切り分け）
 C. 損失: マージン損失（loss-augmented、非gold辺に +c して復号）、
    古典が高い誤りの文の学習重み x5、rich+margin の組合せ
 D. coef別 offset（coef-0.30 で学習）と、coef-0.157/-0.30 学習重みの
    平均アンサンブル

指標: 先生文全体 exact/高い/全部かな/直し壊し重み付き（big・mp、
coef-0.157 と -0.30）、mp対両側、正解経路スコア差
（gold path score - best score。gold path は最安タイリングのため
同一表記の別区切りでも大きく負になる。併せて正解表記の最良
タイリングとの差=表記gap も出す）の平均と >-1/-3/-5 件数、
k-best（k=20、表記重複除去）内 exact 順位 top1/3/5/10/20、
古典が高い90件中での topk と先生 exact 件数。

学習器は boundary_free_shadow.train_offset_weights と同じ semantics
（平均化パーセプトロン、更新ごとに shrink 0.999 と clip +-2、
表記が gold と違うときだけ更新）。shrink は大域スケールとして、
平均化は遅延蓄積として実装し高速化した。ベース条件の再現
（big exact 1489 / coef-0.30 で 1709）で等価性を確認する。

使い方: teacher_score_probe.py [config名 ...]  # 省略時は全部
config名: base hyper sweep rich pair margin highw coef30 ensemble ablation
"""
import collections
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from boundary_free_shadow import load_data
from chunk_diff_shadow import fold_of, sentence_metrics
from lattice_teacher_shadow import is_exact, is_high, is_lenient
from multi_teacher_shadow import (DIGIT, KANJI, PRIMARY, edge_phi,
                                  gold_tiling, path_surface)
from ev2 import nfkc

T0 = time.time()
KBEST = 20
EVAL_COEFS = (PRIMARY, -0.30)
RESULTS = {}   # (config, coef) -> dict
OUTS = {}      # (config, coef) -> {ds: {id: surf}}


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


# ---------- データ準備 ----------
def prepare_items(data):
    n_dup = n_gold_missing = 0
    for name, items in data.items():
        for i, it in items.items():
            it['_ds'] = name
            it['_id'] = i
            it['_fold'] = fold_of(name, it['row'].get('pair', i), 0)
            edges = it['edges']
            n_dup += len(edges) - len(set(edges))
            idx = {}
            for j, e in enumerate(edges):
                idx.setdefault(e, j)
            it['_edge_idx'] = idx
            by_start = collections.defaultdict(list)
            for j, e in enumerate(edges):
                if 0 <= e[0] < e[1] <= it['n']:
                    by_start[e[0]].append(j)
            it['_by_start'] = [by_start.get(p, []) for p in range(it['n'])]
            it['_score0'] = np.array(
                [it['score_by_coef'][0.0][e] for e in edges], dtype=float)
            it['_costk'] = np.array(
                [it['costs'][e] / 1000.0 for e in edges], dtype=float)
            gold = gold_tiling(it)
            if gold is not None and all(e in idx for e in gold):
                it['_gold'] = gold
                it['_gold_idx'] = [idx[e] for e in gold]
                it['_gold_surf'] = path_surface(gold)
                mask = np.ones(len(edges), dtype=bool)
                mask[it['_gold_idx']] = False
                it['_not_gold'] = mask
            else:
                if gold is not None:
                    n_gold_missing += 1
                it['_gold'] = None
                it['_gold_idx'] = []
                it['_gold_surf'] = None
                it['_not_gold'] = None
            it['_base_high'] = is_high(it['base'], it['row']['exp'],
                                       it['pool']['rank'])
            it['_base_ok'] = is_lenient(it['base'], it['row']['exp'])
            it['_classical_set'] = set(it['classical'])
            it['_classical_spans'] = {(e[0], e[1]) for e in it['classical']}
            bounds = {0, it['n']}
            for s, e, _ in it['classical']:
                bounds.add(s)
                bounds.add(e)
            it['_classical_bounds'] = bounds
            it['_phi'] = {}
            # 正解表記の最良タイリング用遷移（nfkc表記がgold部分文字列の辺）
            surf_nfkc = [nfkc(e[2]) for e in edges]
            gold_trans = []
            for exp in it['row']['exp']:
                gold = nfkc(exp)
                trans = collections.defaultdict(list)
                for j, (s, e, _surf) in enumerate(edges):
                    ns = surf_nfkc[j]
                    if not ns:
                        continue
                    pos = gold.find(ns)
                    while pos != -1:
                        trans[(s, pos)].append((e, pos + len(ns), j))
                        pos = gold.find(ns, pos + 1)
                gold_trans.append((len(gold), dict(trans)))
            it['_gold_trans'] = gold_trans
    log(f'準備完了 重複辺{n_dup} gold辺欠落{n_gold_missing} '
        f'gold有 big{sum(1 for it in data["big"].values() if it["_gold"])}'
        f'/4000 mp{sum(1 for it in data["mp"].values() if it["_gold"])}/252 '
        f'高い90中gold有{sum(1 for it in data["big"].values() if it["_base_high"] and it["_gold"])}')


# ---------- 素性構築 ----------
class FeatSpace:
    def __init__(self):
        self.ids = {}
        self.blocks = {}

    def fid(self, name):
        v = self.ids.get(name)
        if v is None:
            v = len(self.ids) + sum(self.blocks.values())
            self.ids[name] = v
        return v

    def block(self, name, size):
        # 名前付き素性と混ざらないよう、ブロックは末尾に積む方式ではなく
        # 先に全ブロックを確保してから名前付きを使う前提で呼ぶ。
        start = sum(self.blocks.values())
        self.blocks[name] = size
        return start

    @property
    def size(self):
        return len(self.ids) + sum(self.blocks.values())


SPECIAL_KANA = set('ーっゃゅょぁぃぅぇぉゎ')


def pattern_feats(rd, surf):
    """(読み,表記) だけで決まる rich 追加素性名。"""
    feats = []
    if KANJI.search(surf) and surf and 'ぁ' <= surf[-1] <= 'ん':
        feats.append('okuri')
    if surf != rd and surf and all('ぁ' <= c <= 'ん' for c in surf):
        feats.append('all_hira_diff')
    if any(c in SPECIAL_KANA for c in surf):
        feats.append('surf_special')
    if any(c in SPECIAL_KANA for c in rd):
        feats.append('rd_special')
    if surf:
        feats.append('sf_first=' + surf[0])
        feats.append('sf_last=' + surf[-1])
        if len(surf) >= 2:
            feats.append('sf_suf2=' + surf[-2:])
    if len(rd) >= 2:
        feats.append('rd_suf2=' + rd[-2:])
    return feats


PHI_SPECS = {
    # kind: (richパターン, 古典/seg素性, その他文脈素性, 古典素性を文脈で分離)
    'base': (False, False, False, False),
    'rich': (True, True, True, False),
    'rich_nocls': (True, False, True, False),
    'rich_clsonly': (False, True, False, False),
    'rich_ctxsplit': (True, True, True, True),
}


def build_phi(data, kind):
    """素性構築。rich では辺 identity 対 id も同時に作る。"""
    use_pattern, use_cls, use_other, ctx_split = PHI_SPECS[kind]
    fs = FeatSpace()
    blk = {}
    if use_pattern or use_cls or use_other:
        # ブロック素性を先に確保（名前付き素性はその後ろに付く）
        # fid() は len(ids)+sum(blocks) を返すのでブロック確保後に呼ぶ
        mul = 2 if ctx_split else 1
        if use_other:
            blk['pos_first'] = fs.block('pos_first', 1)
            blk['pos_last'] = fs.block('pos_last', 1)
            blk['posq'] = fs.block('posq', 5)
        if use_cls:
            blk['in_classical'] = fs.block('in_classical', mul)
            blk['cspan'] = fs.block('cspan', mul)
            blk['cb_both'] = fs.block('cb_both', mul)
            blk['cb_one'] = fs.block('cb_one', mul)
            blk['cb_cross'] = fs.block('cb_cross', mul)
            blk['seg_rank'] = fs.block('seg_rank', 8 * mul)  # 7=absent
            blk['seg_protected'] = fs.block('seg_protected', mul)
        if use_other:
            blk['costpc'] = fs.block('costpc', 6)
            blk['cost_fallback'] = fs.block('cost_fallback', 1)
            blk['exnerpc'] = fs.block('exnerpc', 7)
            blk['ratio'] = fs.block('ratio', 6)
            blk['in_screen'] = fs.block('in_screen', 1)
    cache = {}       # (rd, surf) -> tuple of feat ids
    pair_ids = {}    # (rd, surf) -> pair id（rich のみ）
    prev_ids = {}
    next_ids = {}

    def pattern_ids(rd, surf):
        key = (rd, surf)
        v = cache.get(key)
        if v is None:
            names = edge_phi((0, len(rd), surf), rd)
            if use_pattern:
                names = names + pattern_feats(rd, surf)
            v = tuple(fs.fid(nm) for nm in names)
            cache[key] = v
        return v

    for name, items in data.items():
        for it in items.values():
            reading = it['row']['reading']
            n = it['n']
            screen = it['row'].get('screen') or ''
            cset = it['_classical_set']
            cspans = it['_classical_spans']
            cbounds = it['_classical_bounds']
            seg_rank = it['seg_rank']
            seg_src = it['seg_sources']
            score0 = it['_score0']
            costk = it['_costk']
            screen_cache = {}
            per_edge = []
            pids = []
            has_ctx = bool(screen or it['row'].get('ctx'))
            coff = 1 if (ctx_split and has_ctx) else 0
            for j, (s, e, surf) in enumerate(it['edges']):
                rd = reading[s:e]
                feats = list(pattern_ids(rd, surf))
                if use_other:
                    if s == 0:
                        feats.append(blk['pos_first'])
                    if e == n:
                        feats.append(blk['pos_last'])
                    feats.append(blk['posq'] + min(4, 5 * s // max(n, 1)))
                if use_cls:
                    if (s, e, surf) in cset:
                        feats.append(blk['in_classical'] + coff)
                    elif (s, e) in cspans:
                        feats.append(blk['cspan'] + coff)
                    sb, eb = s in cbounds, e in cbounds
                    if sb and eb:
                        feats.append(blk['cb_both'] + coff)
                    elif sb or eb:
                        feats.append(blk['cb_one'] + coff)
                    if any(s < b < e for b in cbounds):
                        feats.append(blk['cb_cross'] + coff)
                    r = seg_rank.get((s, e, surf))
                    if r is None:
                        feats.append(blk['seg_rank'] + 8 * coff + 7)
                    else:
                        b = (0 if r == 0 else 1 if r == 1 else
                             2 if r <= 3 else 3 if r <= 7 else
                             4 if r <= 15 else 5 if r <= 31 else 6)
                        feats.append(blk['seg_rank'] + 8 * coff + b)
                        src = seg_src.get((s, e, surf), set())
                        if src & {'user_dictionary', 'learned_dictionary'}:
                            feats.append(blk['seg_protected'] + coff)
                if use_other:
                    rdlen = e - s
                    cpc = costk[j] / rdlen
                    feats.append(blk['costpc'] + (
                        0 if cpc < 2 else 1 if cpc < 4 else 2 if cpc < 6
                        else 3 if cpc < 8 else 4 if cpc < 10 else 5))
                    if costk[j] >= 8.0 * rdlen - 1e-9:
                        feats.append(blk['cost_fallback'])
                    epc = score0[j] / rdlen
                    feats.append(blk['exnerpc'] + (
                        0 if epc < -3 else 1 if epc < -2 else 2 if epc < -1
                        else 3 if epc < -0.5 else 4 if epc < 0
                        else 5 if epc < 0.5 else 6))
                    ratio = len(surf) / rdlen
                    feats.append(blk['ratio'] + (
                        0 if ratio < 0.5 else 1 if ratio < 0.8
                        else 2 if ratio < 1.0 else 3 if ratio == 1.0
                        else 4 if ratio <= 1.5 else 5))
                    if s > 0:
                        c = reading[s - 1]
                        v = prev_ids.get(c)
                        if v is None:
                            v = prev_ids[c] = fs.fid('prev_rd=' + c)
                        feats.append(v)
                    if e < n:
                        c = reading[e]
                        v = next_ids.get(c)
                        if v is None:
                            v = next_ids[c] = fs.fid('next_rd=' + c)
                        feats.append(v)
                    if screen and len(surf) >= 2:
                        v = screen_cache.get(surf)
                        if v is None:
                            v = screen_cache[surf] = surf in screen
                        if v:
                            feats.append(blk['in_screen'])
                    if kind == 'rich':
                        key = (rd, surf)
                        pid = pair_ids.get(key)
                        if pid is None:
                            pid = pair_ids[key] = len(pair_ids)
                        pids.append(pid)
                per_edge.append(feats)
            lengths = np.array([len(f) for f in per_edge], dtype=np.int64)
            indptr = np.zeros(len(per_edge) + 1, dtype=np.int64)
            np.cumsum(lengths, out=indptr[1:])
            feat_flat = np.array(
                [f for feats in per_edge for f in feats], dtype=np.int32)
            it['_phi'][kind] = (feat_flat, indptr)
            if kind == 'rich':
                it['_pair_ids'] = np.array(pids, dtype=np.int32)
    log(f'素性[{kind}] 次元{fs.size} パターン種{len(cache)}'
        + (f' 辺identity種{len(pair_ids)}' if kind == 'rich' else ''))
    return fs.size, len(pair_ids)


def phi_offset(it, kind, w, f_rich=None):
    feat_flat, indptr = it['_phi']['rich' if kind == 'richpair' else kind]
    off = np.add.reduceat(w[feat_flat], indptr[:-1]) \
        if len(feat_flat) else np.zeros(len(it['edges']))
    if kind == 'richpair':
        off = off + w[f_rich + it['_pair_ids']]
    return off


def edge_feats(it, kind, edge_idx, f_rich=None):
    feat_flat, indptr = it['_phi']['rich' if kind == 'richpair' else kind]
    out = []
    for j in edge_idx:
        out.extend(feat_flat[indptr[j]:indptr[j + 1]].tolist())
        if kind == 'richpair':
            out.append(f_rich + int(it['_pair_ids'][j]))
    return out


# ---------- 復号 ----------
def viterbi(it, scores):
    """scores: list[float]。戻り値 (edge idx list, best score)。"""
    n = it['n']
    edges = it['edges']
    best = [-1e18] * (n + 1)
    best[0] = 0.0
    back = [None] * (n + 1)
    for pos in range(n):
        bp = best[pos]
        if bp <= -1e17:
            continue
        for j in it['_by_start'][pos]:
            e = edges[j][1]
            v = bp + scores[j]
            if v > best[e]:
                best[e] = v
                back[e] = (pos, j)
    if back[n] is None:
        return [], -1e18
    path, j = [], n
    while j > 0:
        pos, ej = back[j]
        path.append(ej)
        j = pos
    return path[::-1], best[n]


def gold_surf_best(it, scores):
    """正解表記（いずれかのexp）の最良タイリングスコア。無ければNone。"""
    n = it['n']
    best_all = None
    for gold_len, trans in it['_gold_trans']:
        best_at = [dict() for _ in range(n + 1)]
        best_at[0][0] = 0.0
        for pos in range(n + 1):
            for gpos, sc in best_at[pos].items():
                for e, gend, j in trans.get((pos, gpos), []):
                    v = sc + scores[j]
                    if v > best_at[e].get(gend, -1e18):
                        best_at[e][gend] = v
        v = best_at[n].get(gold_len)
        if v is not None and (best_all is None or v > best_all):
            best_all = v
    return best_all


def kbest_rank(it, scores, k=KBEST):
    """exact 表記の k-best 内順位（1始まり、無ければ None）。"""
    n = it['n']
    edges = it['edges']
    best_at = [None] * (n + 1)
    best_at[n] = [(0.0, '')]
    for pos in range(n - 1, -1, -1):
        cand = []
        for j in it['_by_start'][pos]:
            e, surf = edges[j][1], edges[j][2]
            rest = best_at[e]
            if not rest:
                continue
            sj = scores[j]
            for sc, rs in rest:
                cand.append((sj + sc, surf + rs))
        cand.sort(key=lambda x: -x[0])
        seen, kept = set(), []
        for sc, surf in cand:
            key = nfkc(surf)
            if key in seen:
                continue
            seen.add(key)
            kept.append((sc, surf))
            if len(kept) >= k:
                break
        best_at[pos] = kept
    for rank, (sc, surf) in enumerate(best_at[0] or [], 1):
        if is_exact(surf, it['row']['exp']):
            return rank
    return None


# ---------- 学習（平均化パーセプトロン、既存と同 semantics） ----------
def train_fold(train_items, kind, coef, epochs=2, lr=0.05, shrink=0.999,
               margin_c=0.0, high_weight=1.0, mp_weight=1.0, f_dim=0,
               f_rich=None):
    w_raw = np.zeros(f_dim)
    wsum = np.zeros(f_dim)
    last_cumg = np.zeros(f_dim)
    g = 1.0
    cumg = 0.0
    step = 0
    for _ in range(epochs):
        for it in train_items:
            off = phi_offset(it, kind, w_raw, f_rich)
            scores = it['_score0'] + coef * it['_costk'] + g * off
            if margin_c:
                scores = scores.copy()
                scores[it['_not_gold']] += margin_c
            path, _ = viterbi(it, scores.tolist())
            pred_surf = ''.join(it['edges'][j][2] for j in path)
            if pred_surf != it['_gold_surf']:
                delta = collections.Counter()
                wgt = lr * (high_weight if it['_base_high'] else 1.0) \
                    * (mp_weight if it['_ds'] == 'mp' else 1.0)
                for f in edge_feats(it, kind, it['_gold_idx'], f_rich):
                    delta[f] += wgt
                for f in edge_feats(it, kind, path, f_rich):
                    delta[f] -= wgt
                g_new = g * shrink
                for f, d in delta.items():
                    if d == 0.0:
                        continue
                    wsum[f] += w_raw[f] * (cumg - last_cumg[f])
                    last_cumg[f] = cumg
                    actual = (g * w_raw[f] + d) * shrink
                    actual = max(-2.0, min(2.0, actual))
                    w_raw[f] = actual / g_new
                g = g_new
            step += 1
            cumg += g
    wsum += w_raw * (cumg - last_cumg)
    return wsum / max(step, 1)


def train_oof(data, kind, coef=PRIMARY, f_dim=0, f_rich=None, **kw):
    weights = {}
    all_items = [(name, it) for name, items in data.items()
                 for it in items.values() if it['_gold'] is not None]
    for fold in range(5):
        train = [it for _, it in all_items if it['_fold'] != fold]
        weights[fold] = train_fold(train, kind, coef, f_dim=f_dim,
                                   f_rich=f_rich, **kw)
    return weights


# ---------- 評価 ----------
def evaluate(data, config, weights, kind, coefs=EVAL_COEFS,
             kbest_coefs=(PRIMARY,), alpha=1.0, f_rich=None,
             store=True):
    for coef in coefs:
        outs = {}
        gaps = {'big': [], 'mp': []}
        sgaps = {'big': [], 'mp': []}
        ranks = {'big': [], 'mp': []}
        high = dict(n=0, gold=0, exact=0, gaps=[], sgaps=[], ranks=[])
        for name, items in data.items():
            outs[name] = {}
            for i, it in items.items():
                if weights is None:
                    off = 0.0
                else:
                    off = alpha * phi_offset(
                        it, kind, weights[it['_fold']], f_rich)
                scores = it['_score0'] + coef * it['_costk'] + off
                slist = scores.tolist()
                path, best = viterbi(it, slist)
                surf = ''.join(it['edges'][j][2] for j in path) or it['base']
                outs[name][i] = surf
                if it['_gold'] is not None:
                    gap = float(sum(scores[j] for j in it['_gold_idx'])
                                - best)
                    gaps[name].append(gap)
                else:
                    gap = None
                gsb = gold_surf_best(it, slist)
                sgap = float(gsb - best) if gsb is not None else None
                if sgap is not None:
                    sgaps[name].append(sgap)
                rank = kbest_rank(it, slist) if coef in kbest_coefs else None
                if coef in kbest_coefs:
                    ranks[name].append(rank)
                if name == 'big' and it['_base_high']:
                    high['n'] += 1
                    high['exact'] += is_exact(surf, it['row']['exp'])
                    if gap is not None:
                        high['gold'] += 1
                        high['gaps'].append(gap)
                    if sgap is not None:
                        high['sgaps'].append(sgap)
                    if coef in kbest_coefs:
                        high['ranks'].append(rank)
        res = {}
        for name, items in data.items():
            m = sentence_metrics(name, items, outs[name])
            gp = gaps[name]
            sgp = sgaps[name]
            res[name] = dict(
                m=m, gap_mean=float(np.mean(gp)) if gp else None,
                gap_med=float(np.median(gp)) if gp else None,
                gap0=sum(1 for x in gp if x > -1e-9),
                gap1=sum(1 for x in gp if x > -1),
                gap3=sum(1 for x in gp if x > -3),
                gap5=sum(1 for x in gp if x > -5),
                n_gold=len(gp),
                sgap_mean=float(np.mean(sgp)) if sgp else None,
                sgap_med=float(np.median(sgp)) if sgp else None,
                sgap0=sum(1 for x in sgp if x > -1e-9),
                sgap1=sum(1 for x in sgp if x > -1),
                sgap3=sum(1 for x in sgp if x > -3),
                sgap5=sum(1 for x in sgp if x > -5),
                n_sgold=len(sgp),
                top={t: sum(1 for r in ranks[name] if r and r <= t)
                     for t in (1, 3, 5, 10, 20)} if coef in kbest_coefs
                else None)
        res['high90'] = dict(
            n=high['n'], gold=high['gold'], exact=high['exact'],
            gap_mean=float(np.mean(high['gaps'])) if high['gaps'] else None,
            gap1=sum(1 for x in high['gaps'] if x > -1),
            gap3=sum(1 for x in high['gaps'] if x > -3),
            gap5=sum(1 for x in high['gaps'] if x > -5),
            sgap_mean=float(np.mean(high['sgaps'])) if high['sgaps']
            else None,
            sgap1=sum(1 for x in high['sgaps'] if x > -1),
            sgap3=sum(1 for x in high['sgaps'] if x > -3),
            sgap5=sum(1 for x in high['sgaps'] if x > -5),
            n_sgold=len(high['sgaps']),
            top={t: sum(1 for r in high['ranks'] if r and r <= t)
                 for t in (1, 3, 5, 10, 20)} if coef in kbest_coefs
            else None)
        if store:
            RESULTS[(config, coef)] = res
            OUTS[(config, coef)] = outs
        print_result(config, coef, res)
    return outs


def print_result(config, coef, res):
    for name in ('big', 'mp'):
        r, m = res[name], res[name]['m']
        top = (f" top1/3/5/10/20={r['top'][1]}/{r['top'][3]}/{r['top'][5]}"
               f"/{r['top'][10]}/{r['top'][20]}") if r['top'] else ''
        both = f" 対両側{m['both']}/126" if name == 'mp' else ''
        log(f"[{config}] coef{coef} {name} exact{m['exact']} 高い{m['high']} "
            f"全部かな{m['allkana']} 直し{m['fix']}/壊し{m['brk']} "
            f"重み付き{m['weighted']}{both} | gap平均{r['gap_mean']:.3f} "
            f"中央{r['gap_med']:.3f} gap0/>-1/>-3/>-5="
            f"{r['gap0']}/{r['gap1']}/{r['gap3']}/{r['gap5']}"
            f"(gold{r['n_gold']}) | 表記gap平均{r['sgap_mean']:.3f} "
            f"中央{r['sgap_med']:.3f} 0/>-1/>-3/>-5="
            f"{r['sgap0']}/{r['sgap1']}/{r['sgap3']}/{r['sgap5']}"
            f"(表記gold{r['n_sgold']}){top}")
    h = res['high90']
    top = (f" top1/3/5/10/20={h['top'][1]}/{h['top'][3]}/{h['top'][5]}"
           f"/{h['top'][10]}/{h['top'][20]}") if h['top'] else ''
    log(f"[{config}] coef{coef} 高い{h['n']}中 先生exact{h['exact']} "
        f"gap平均{h['gap_mean']:.3f} gap>-1/>-3/>-5="
        f"{h['gap1']}/{h['gap3']}/{h['gap5']}(gold{h['gold']}) "
        f"表記gap平均{h['sgap_mean']:.3f} >-1/>-3/>-5="
        f"{h['sgap1']}/{h['sgap3']}/{h['sgap5']}(表記gold{h['n_sgold']}){top}")


def exact_diff(data, config, coef, ref='base'):
    if (config, coef) not in OUTS or (ref, coef) not in OUTS:
        return
    parts = []
    for name, items in data.items():
        gain = lost = 0
        for i, it in items.items():
            a = is_exact(OUTS[(ref, coef)][name][i], it['row']['exp'])
            b = is_exact(OUTS[(config, coef)][name][i], it['row']['exp'])
            gain += b and not a
            lost += a and not b
        parts.append(f'{name} exact増{gain}/減{lost}')
    log(f'[{config}] coef{coef} vs {ref}: ' + ' '.join(parts))


# ---------- 本体 ----------
def run(selected):
    data = load_data()
    prepare_items(data)

    def want(*names):
        return not selected or any(n in selected for n in names)

    # 基準: offsetなし
    evaluate(data, 'no_offset', None, 'base')

    f_base, _ = build_phi(data, 'base')
    weights = {}
    if want('base', 'hyper', 'sweep', 'margin', 'highw', 'coef30',
            'ensemble', 'ablation'):
        log('== ベース offset 再現（ep2 lr0.05 coef-0.157）')
        weights['base'] = train_oof(data, 'base', f_dim=f_base)
        evaluate(data, 'base', weights['base'], 'base',
                 kbest_coefs=EVAL_COEFS)
    if want('hyper'):
        for tag, kw in (('base_ep6_lr02', dict(epochs=6, lr=0.02)),
                        ('base_ep2_lr10', dict(epochs=2, lr=0.10)),
                        ('base_ep1_lr05', dict(epochs=1, lr=0.05))):
            log(f'== A hyper {tag} {kw}')
            w = train_oof(data, 'base', f_dim=f_base, **kw)
            evaluate(data, tag, w, 'base')
            exact_diff(data, tag, PRIMARY)
    if want('sweep'):
        log('== A alpha/coef 掃引（ベース重み、再学習なし）')
        for alpha in (0.5, 0.75, 1.25, 1.5, 2.0):
            evaluate(data, f'base_alpha{alpha}', weights['base'], 'base',
                     kbest_coefs=(), alpha=alpha)
        for coef in (-0.05, -0.10, -0.20, -0.25, -0.35, -0.40, -0.45,
                     -0.50, -0.60, -0.80):
            evaluate(data, 'base_coefsweep', weights['base'], 'base',
                     coefs=(coef,), kbest_coefs=(), store=False)
    if want('margin'):
        log('== C マージン loss-augmented c=0.2（base素性）')
        w = train_oof(data, 'base', f_dim=f_base, margin_c=0.2)
        evaluate(data, 'base_margin02', w, 'base')
        exact_diff(data, 'base_margin02', PRIMARY)
        log('== C マージン c=0.05（base素性）')
        w = train_oof(data, 'base', f_dim=f_base, margin_c=0.05)
        evaluate(data, 'base_margin005', w, 'base')
        exact_diff(data, 'base_margin005', PRIMARY)
    if want('highw'):
        log('== C 高い誤り文の学習重み x5（base素性）')
        w = train_oof(data, 'base', f_dim=f_base, high_weight=5.0)
        evaluate(data, 'base_highw5', w, 'base')
        exact_diff(data, 'base_highw5', PRIMARY)
    if want('coef30', 'ensemble'):
        log('== D coef-0.30 で学習した offset（base素性）')
        weights['coef30'] = train_oof(data, 'base', coef=-0.30,
                                      f_dim=f_base)
        evaluate(data, 'base_coef30train', weights['coef30'], 'base',
                 kbest_coefs=EVAL_COEFS)
        exact_diff(data, 'base_coef30train', -0.30)
    if want('ensemble'):
        log('== D 重み平均アンサンブル w(-0.157)+w(-0.30) /2')
        w = {f: (weights['base'][f] + weights['coef30'][f]) / 2
             for f in range(5)}
        evaluate(data, 'base_wavg_ens', w, 'base',
                 kbest_coefs=EVAL_COEFS)
        exact_diff(data, 'base_wavg_ens', PRIMARY)
        exact_diff(data, 'base_wavg_ens', -0.30)

    if want('ablation'):
        # rich の big大勝ち・mp崩れの帰属切り分け
        for kind, tag, kw in (
                ('rich_nocls', 'rich_nocls', {}),
                ('rich_clsonly', 'rich_clsonly', {}),
                ('rich_ctxsplit', 'rich_ctxsplit', {}),
                ('rich', 'rich_mpweight8', dict(mp_weight=8.0))):
            log(f'== B ablation {tag}')
            f_dim, _ = build_phi(data, kind)
            w = train_oof(data, kind, f_dim=f_dim, **kw)
            evaluate(data, tag, w, kind)
            exact_diff(data, tag, PRIMARY)
            exact_diff(data, tag, -0.30)
            for items in data.values():
                for it in items.values():
                    it['_phi'].pop(kind, None)
    if want('rich', 'pair', 'margin'):
        f_rich, f_pair = build_phi(data, 'rich')
    if want('rich'):
        log('== B rich素性 ep2 lr0.05')
        w = train_oof(data, 'rich', f_dim=f_rich)
        evaluate(data, 'rich', w, 'rich')
        exact_diff(data, 'rich', PRIMARY)
        exact_diff(data, 'rich', -0.30)
        log('== B rich素性 ep6 lr0.02')
        w = train_oof(data, 'rich', f_dim=f_rich, epochs=6, lr=0.02)
        evaluate(data, 'rich_ep6_lr02', w, 'rich')
        exact_diff(data, 'rich_ep6_lr02', PRIMARY)
    if want('pair'):
        log('== B rich+辺identity(読み,表記) ep2 lr0.05')
        w = train_oof(data, 'richpair', f_dim=f_rich + f_pair,
                      f_rich=f_rich)
        evaluate(data, 'rich_pair', w, 'richpair', f_rich=f_rich)
        exact_diff(data, 'rich_pair', PRIMARY)
        exact_diff(data, 'rich_pair', -0.30)
    if want('margin'):
        log('== C rich+マージン c=0.2')
        w = train_oof(data, 'rich', f_dim=f_rich, margin_c=0.2)
        evaluate(data, 'rich_margin02', w, 'rich')
        exact_diff(data, 'rich_margin02', PRIMARY)
        exact_diff(data, 'rich_margin02', -0.30)

    log('== まとめ（coef-0.157 / coef-0.30）')
    for (config, coef), res in RESULTS.items():
        b, mp, h = res['big']['m'], res['mp']['m'], res['high90']
        top5 = res['big']['top'][5] if res['big']['top'] else '-'
        htop5 = h['top'][5] if h['top'] else '-'
        log(f"{config:22s} coef{coef:<7} big exact{b['exact']} 高い{b['high']} "
            f"かな{b['allkana']} 重み{b['weighted']} top5={top5} "
            f"gap{res['big']['gap_mean']:.3f} "
            f"表記gap{res['big']['sgap_mean']:.3f} | mp exact{mp['exact']} "
            f"両側{mp['both']} 重み{mp['weighted']} | "
            f"高い90 exact{h['exact']} top5={htop5} gap{h['gap_mean']:.3f} "
            f"表記gap{h['sgap_mean']:.3f}")


if __name__ == '__main__':
    run(sys.argv[1:])
