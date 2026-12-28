#!/usr/bin/env python3
"""Exner係数（cost_scale等）の調整用/検証分割（2026-12-28）。

前回（lattice_teacher_shadow.py sweep）: 最小対調整用126対で
コスト項付き全ラティス（latonly）係数-0.157で対両側66/126、
係数-0.40で71/126。ただし係数は同一セット内選択（in-sample）。

本スクリプトは既存のExnerスコアキャッシュ（eval-out16、再推論なし）から
教師出力（Viterbi無条件採用、ゲート版は別枠）を係数グリッド分だけ作り直し、
最小対を族単位で分割して「調整側で係数を選び、検証側で評価」する。

族の定義: pair_id末尾番号が同じ screen/left/intra の3対は同じ同音異義語族
（screen/leftは読み・手がかり文が同一、intraも同じ競合語対）なので同じfoldへ。
segmentation 3対は番号が衝突するため対自体を族とする。計44族126対252件。
報告用80対は使わない。notation除外、文脈は左+画面（前回と同条件）。

選択規則（事前に固定、複数併記）:
  both    : 対両側最大（最小対の主指標）。同点は重み付き→exact→高い少→全部かな少→|係数|小
  weighted: 直し-2*壊し最大。同点は対両側→exact→高い少→全部かな少→|係数|小
  exact   : exact最大。同点は対両側→重み付き→高い少→全部かな少→|係数|小
直し/壊しは現行final比・lenient判定、高いはrepair_cost high（前回と同定義）、
全部かなは minimal_pairs.kana_kind の 'all' 定義（正解に漢字があり出力核が全かな）。

係数グリッド: cost係数 × draft_bias{0, 設定値0.11}。fallback_biasは前回
拡張集合で暴走したため入れない（latonlyではかな辺自体が無い）。
辺集合は latonly（全ラティス辺のみ）を主とし、seg / latfb は感度確認の別枠。
マージンゲート（教師経路- draft経路スコア差の閾値）も別枠で同じCVにかける。

big（4000件、左文脈なし）では、最小対で選ばれた係数が転移するかを見る。
big自体も前回掃引済みなので、これは未使用ホールドアウトではなく転移確認。

使い方: exner_cv.py [--repeats 500] [--seed 20261228]
結果JSONは ~/workspace/tools/eval-out16/exner_cv.json へ。
"""
import collections
import json
import os
import re
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from ev2 import nfkc
from lattice_teacher_shadow import (TOOLS, OUT, load_all, load_cache,
                                    is_exact, is_lenient, is_high)

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KANA = re.compile(r'^[ぁ-ゖァ-ヺー・]+$')
NON_CORE = re.compile(r'[^ぁ-ゖァ-ヺー・㐀-䶿一-鿿豈-﫿々]')

CFG = json.load(open(os.path.join(TOOLS, 'exner/exner-lm.json')))
COEFS = [0.0, -0.05, -0.10, CFG['cost_scale'], -0.20, -0.25, -0.30, -0.35,
         -0.40, -0.45, -0.50, -0.60, -0.80, -1.00]
COEFS_BIG_EXTRA = [-1.25, -1.50, -2.00, -3.00]
DBIASES = [0.0, CFG['draft_bias']]
# ゲートは (閾値, strict)。strict>0 は「教師経路がdraft経路を厳密に上回る時だけ採用」
# = 教師がdraft(pool0)を再現するだけなら現行finalを残す方針。
# 前回sweepの gate>=0 は浮動小数誤差で実質これになっていたため、明示して測り直す。
GATES = [(0.0, True), (0.5, False), (1.0, False), (1.5, False),
         (2.0, False), (3.0, False), (5.0, False)]
METRICS = ['exact', 'both', 'fix', 'brk', 'weighted', 'high', 'allkana',
           'err', 'changed', 'rescued', 'newhigh']


def is_allkana(out, exp):
    if is_exact(out, exp):
        return False
    core = NON_CORE.sub('', nfkc(out))
    return bool(core and not KANJI.search(core) and KANA.match(core)
                and any(KANJI.search(x) for x in exp))


class Dataset:
    """教師出力を係数グリッド分計算し、件単位の判定フラグ行列に落とす。"""

    def __init__(self, name):
        self.name = name
        self.rows, self.pool, self.segs, self.draft, self.lat = load_all(name)
        self.ids = list(self.rows)
        self.base = {i: self.pool[i]['final'] for i in self.ids}
        self._flag_cache = {}
        self.base_flags = {i: self.flags(i, self.base[i]) for i in self.ids}

    def flags(self, i, out):
        key = (i, out)
        f = self._flag_cache.get(key)
        if f is None:
            r = self.rows[i]
            ex = is_exact(out, r['exp'])
            ok = ex or is_lenient(out, r['exp'])
            f = (ex, ok, is_high(out, r['exp'], self.pool[i]['rank']),
                 is_allkana(out, r['exp']))
            self._flag_cache[key] = f
        return f

    def teacher(self, subset, coefs):
        """subset辺集合で (coef, dbias) 全組み合わせの出力とマージンを返す。

        返り値: configs=[(coef,dbias)], outs[config][id], margins[config][id]
        辺コストは前回sweepと同一: adjustedScore、無ければ8000*読み長。
        """
        cache = load_cache(self.name, 'seg' if subset == 'seg' else 'latfb')
        configs = [(c, d) for c in coefs for d in DBIASES]
        outs = [dict() for _ in configs]
        margins = [dict() for _ in configs]
        for i in self.ids:
            rec = cache[i]
            draftset = set(rec['draft'])
            reading = self.rows[i]['reading']
            n = len(reading)
            by_start = [[] for _ in range(n)]
            draft_edges = []
            for (s, e, surf), sc in zip(rec['edges'], rec['scores']):
                cost = self.lat[i].get((s, e, surf))
                if subset == 'latonly' and cost is None:
                    continue
                c = (cost if cost is not None else 8000 * (e - s)) / 1000.0
                is_draft = (s, e, surf) in draftset
                if 0 <= s < e <= n:
                    by_start[s].append((e, surf, sc, c, is_draft))
                if is_draft:
                    draft_edges.append((sc, c))
            for ci, (coef, dbias) in enumerate(configs):
                best = [-1e18] * (n + 1)
                best[0] = 0.0
                back = [None] * (n + 1)
                for s in range(n):
                    if best[s] <= -1e17:
                        continue
                    bs = best[s]
                    for e, surf, sc, c, is_draft in by_start[s]:
                        v = bs + sc + coef * c + (dbias if is_draft else 0.0)
                        if v > best[e]:
                            best[e] = v
                            back[e] = (s, surf)
                if back[n] is None:
                    outs[ci][i] = self.base[i]
                    margins[ci][i] = float('-inf')
                    continue
                parts, j = [], n
                while j > 0:
                    s, surf = back[j]
                    parts.append(surf)
                    j = s
                outs[ci][i] = ''.join(parts[::-1])
                draft_score = sum(sc + coef * c + dbias
                                  for sc, c in draft_edges)
                if len(draft_edges) == len(rec['draft']):
                    mg = best[n] - draft_score
                    margins[ci][i] = 0.0 if abs(mg) < 1e-9 else mg
                else:
                    margins[ci][i] = float('inf')
        return configs, outs, margins

    @staticmethod
    def _adopt(margin, gate):
        th, strict = gate
        return margin > th if strict else margin >= th

    def item_matrix(self, outs_list, margins_list=None, gate=None):
        """config×件の指標寄与行列 dict[metric] -> (C,N) int配列。

        gate指定時は margin>=gate の件だけ教師出力を採用し他は現行final。
        both は対単位なので別に pair_matrix で作る（mpのみ）。
        """
        C, N = len(outs_list), len(self.ids)
        mat = {m: np.zeros((C, N), dtype=np.int64)
               for m in METRICS if m != 'both'}
        for ci, outs in enumerate(outs_list):
            for ni, i in enumerate(self.ids):
                adopt = gate is None or self._adopt(margins_list[ci][i], gate)
                out = outs[i] if adopt else self.base[i]
                ex, ok, high, kana = self.flags(i, out)
                bex, bok, bhigh, bkana = self.base_flags[i]
                changed = adopt and nfkc(out) != nfkc(self.base[i])
                mat['exact'][ci, ni] = ex
                mat['err'][ci, ni] = not ok
                mat['high'][ci, ni] = high
                mat['allkana'][ci, ni] = kana
                mat['changed'][ci, ni] = changed
                mat['fix'][ci, ni] = changed and ok and not bok
                mat['brk'][ci, ni] = changed and bok and not ok
                mat['rescued'][ci, ni] = changed and bhigh and ok
                mat['newhigh'][ci, ni] = changed and high and not bhigh
        mat['weighted'] = mat['fix'] - 2 * mat['brk']
        return mat

    def pair_matrix(self, outs_list, margins_list=None, gate=None):
        """config×対 の両側exact行列と、対→件index対応を返す（mpのみ）。"""
        pairs = collections.OrderedDict()
        for ni, i in enumerate(self.ids):
            pairs.setdefault(self.rows[i]['pair'], []).append(ni)
        self.pair_ids = list(pairs)
        self.pair_items = [pairs[p] for p in self.pair_ids]
        C = len(outs_list)
        both = np.zeros((C, len(self.pair_ids)), dtype=np.int64)
        for ci, outs in enumerate(outs_list):
            for pi, nis in enumerate(self.pair_items):
                ok = True
                for ni in nis:
                    i = self.ids[ni]
                    adopt = gate is None or self._adopt(margins_list[ci][i], gate)
                    out = outs[i] if adopt else self.base[i]
                    ok = ok and self.flags(i, out)[0]
                both[ci, pi] = ok
        return both


def fmt(m, n_items, n_pairs=None):
    s = (f"exact {m['exact']}/{n_items} 直し{m['fix']}/壊し{m['brk']} "
         f"重み付き{m['weighted']:+d} 高い{m['high']} "
         f"(救済{m['rescued']}/新規{m['newhigh']}) 全部かな{m['allkana']} "
         f"誤{m['err']} 変更{m['changed']}")
    if n_pairs:
        s += f" 対両側 {m['both']}/{n_pairs}"
    return s


def totals(mat, both=None):
    """全件合計を config ごとの dict リストにする。"""
    out = []
    C = next(iter(mat.values())).shape[0]
    for ci in range(C):
        m = {k: int(v[ci].sum()) for k, v in mat.items()}
        if both is not None:
            m['both'] = int(both[ci].sum())
        out.append(m)
    return out


RULE_KEYS = {
    'both': lambda m, cfg: (m['both'], m['weighted'], m['exact'],
                            -m['high'], -m['allkana'], -abs(cfg[0]), -cfg[1]),
    'weighted': lambda m, cfg: (m['weighted'], m['both'], m['exact'],
                                -m['high'], -m['allkana'], -abs(cfg[0]), -cfg[1]),
    'exact': lambda m, cfg: (m['exact'], m['both'], m['weighted'],
                             -m['high'], -m['allkana'], -abs(cfg[0]), -cfg[1]),
}


def choose(metric_list, configs, rule):
    key = RULE_KEYS[rule]
    return max(range(len(configs)), key=lambda ci: key(metric_list[ci], configs[ci]))


# ---------- CV ----------
def families(ds):
    """族 -> 対indexリスト。族単位でfoldへ割り当てる。"""
    fam = collections.OrderedDict()
    for pi, pid in enumerate(ds.pair_ids):
        key = pid if '-seg-' in pid else pid.rsplit('-', 1)[-1]
        fam.setdefault(key, []).append(pi)
    return fam


def make_folds(fam, seed, k=5):
    """族をシャッフルし、対数が均等になるよう貪欲に割り当てる。"""
    rng = np.random.default_rng(seed)
    keys = list(fam)
    rng.shuffle(keys)
    # 大きい族から置く（同サイズ内はシャッフル順）
    keys.sort(key=lambda key: -len(fam[key]))
    folds = [[] for _ in range(k)]       # 対index
    fold_fams = [[] for _ in range(k)]
    sizes = [0] * k
    for key in keys:
        f = int(np.argmin(sizes))
        folds[f].extend(fam[key])
        fold_fams[f].append(key)
        sizes[f] += len(fam[key])
    return folds, fold_fams


class Arm:
    """1つの候補集合（辺集合×係数×dbias、ゲート版は閾値もconfigに含む）。"""

    def __init__(self, label, configs, mat, both, ds):
        self.label = label
        self.configs = configs          # (coef, dbias) or (coef, dbias, gate)
        self.mat = mat
        self.both = both
        self.ds = ds
        self.full = totals(mat, both)
        # 件index -> 対index
        self.item_pair = np.zeros(len(ds.ids), dtype=np.int64)
        for pi, nis in enumerate(ds.pair_items):
            for ni in nis:
                self.item_pair[ni] = pi

    def fold_metrics(self, val_pairs):
        """検証fold（対index列）について train/val の config別指標を返す。"""
        val_items = np.concatenate([self.ds.pair_items[pi] for pi in val_pairs])
        val, train = [], []
        sums_val = {k: v[:, val_items].sum(axis=1) for k, v in self.mat.items()}
        both_val = self.both[:, val_pairs].sum(axis=1)
        for ci in range(len(self.configs)):
            vm = {k: int(sums_val[k][ci]) for k in self.mat}
            vm['both'] = int(both_val[ci])
            tm = {k: self.full[ci][k] - vm[k] for k in vm}
            val.append(vm)
            train.append(tm)
        return train, val, len(val_items)

    def cv_folds(self, folds, fold_fams, rules):
        """与えたfold分割（検証対index列のリスト）で選択→検証を行う。"""
        result = {r: dict(chosen=[], oof=collections.Counter()) for r in rules}
        detail = []
        for fi, val_pairs in enumerate(folds):
            train, val, n_val_items = self.fold_metrics(val_pairs)
            row = dict(fold=fi, families=fold_fams[fi],
                       n_pairs=len(val_pairs), n_items=n_val_items, rules={})
            for rule in rules:
                ci = choose(train, self.configs, rule)
                result[rule]['chosen'].append(ci)
                result[rule]['oof'].update(val[ci])
                row['rules'][rule] = dict(config=self.configs[ci],
                                          train=train[ci], val=val[ci])
            detail.append(row)
        for rule in rules:
            result[rule]['oof'] = dict(result[rule]['oof'])
        return result, detail

    def cv_once(self, fam, seed, rules):
        folds, fold_fams = make_folds(fam, seed)
        result = {r: dict(chosen=[], oof=collections.Counter()) for r in rules}
        detail = []
        for fi, val_pairs in enumerate(folds):
            train, val, n_val_items = self.fold_metrics(val_pairs)
            row = dict(fold=fi, families=fold_fams[fi],
                       n_pairs=len(val_pairs), n_items=n_val_items, rules={})
            for rule in rules:
                ci = choose(train, self.configs, rule)
                result[rule]['chosen'].append(ci)
                result[rule]['oof'].update(val[ci])
                row['rules'][rule] = dict(config=self.configs[ci],
                                          train=train[ci], val=val[ci])
            detail.append(row)
        for rule in rules:
            result[rule]['oof'] = dict(result[rule]['oof'])
        return result, detail


def cfg_label(cfg):
    s = f"係数{cfg[0]:.3f} dbias{cfg[1]:.2f}"
    if len(cfg) > 2:
        s += f" gate>{cfg[2]:g}" if cfg[3] else f" gate>={cfg[2]:g}"
    return s


def main():
    repeats = 500
    seed = 20261228
    argv = sys.argv[1:]
    if '--repeats' in argv:
        repeats = int(argv[argv.index('--repeats') + 1])
    if '--seed' in argv:
        seed = int(argv[argv.index('--seed') + 1])
    t0 = time.time()
    report = {}

    # ----- 最小対 -----
    ds = Dataset('mp')
    base_m = totals(ds.item_matrix([{i: ds.base[i] for i in ds.ids}]),
                    ds.pair_matrix([{i: ds.base[i] for i in ds.ids}]))[0]
    print(f"== 最小対調整用 {len(ds.ids)}件（報告用80対未使用、左+画面）")
    print(f"現行final: {fmt(base_m, len(ds.ids), 126)}")

    arms = {}
    teacher_cache = {}
    for subset in ('latonly', 'seg', 'latfb'):
        configs, outs, margins = ds.teacher(subset, COEFS)
        teacher_cache[subset] = (configs, outs, margins)
        mat = ds.item_matrix(outs)
        both = ds.pair_matrix(outs)
        arms[subset] = Arm(subset, configs, mat, both, ds)

    # 前回数字の再現確認
    lat = arms['latonly']
    for coef, want_both, want_exact in ((CFG['cost_scale'], 66, 182),
                                        (-0.40, 71, 192)):
        ci = lat.configs.index((coef, 0.0))
        m = lat.full[ci]
        assert (m['both'], m['exact']) == (want_both, want_exact), (coef, m)
    print("再現確認: latonly 係数-0.157 対両側66 exact182 / 係数-0.40 対両側71 exact192 OK")

    # ゲート版アーム（latonly、係数×dbias×閾値）
    configs, outs, margins = teacher_cache['latonly']
    g_configs, g_mats, g_boths = [], [], []
    for gate in GATES:
        g_configs += [(c, d, gate[0], gate[1]) for c, d in configs]
        g_mats.append(ds.item_matrix(outs, margins, gate))
        g_boths.append(ds.pair_matrix(outs, margins, gate))
    g_mat = {k: np.vstack([m[k] for m in g_mats]) for k in g_mats[0]}
    arms['latonly+gate'] = Arm('latonly+gate', g_configs, g_mat,
                               np.vstack(g_boths), ds)

    # 全件（in-sample）曲線: latonly
    print("\n-- 全件in-sample曲線 latonly（無条件採用）")
    for ci, cfg in enumerate(lat.configs):
        print(f"  {cfg_label(cfg)}: {fmt(lat.full[ci], len(ds.ids), 126)}")
    report['mp_full_latonly'] = [
        dict(config=list(cfg), **lat.full[ci])
        for ci, cfg in enumerate(lat.configs)]

    fam = families(ds)
    print(f"\n族: {len(fam)}族（同音異義語41族×3対 + seg3族×1対 = 126対）")
    rules = ('both', 'weighted', 'exact')

    for label, arm in arms.items():
        print(f"\n== CV [{label}] 候補{len(arm.configs)}通り 5-fold族単位 "
              f"seed={seed} + 繰り返し{repeats}回")
        for rule in rules:
            ci = choose(arm.full, arm.configs, rule)
            print(f"  in-sample最良[{rule}]: {cfg_label(arm.configs[ci])} "
                  f"{fmt(arm.full[ci], len(ds.ids), 126)}")
        # 代表seedの詳細
        res, detail = arm.cv_once(fam, seed, rules)
        for row in detail:
            print(f"  fold{row['fold']} 検証{row['n_pairs']}対/{row['n_items']}件 "
                  f"族{','.join(sorted(row['families']))}")
            for rule in rules:
                r = row['rules'][rule]
                print(f"    [{rule}] 選択 {cfg_label(r['config'])} | "
                      f"調整側 {fmt(r['train'], len(ds.ids) - row['n_items'], 126 - row['n_pairs'])} | "
                      f"検証側 {fmt(r['val'], row['n_items'], row['n_pairs'])}")
        for rule in rules:
            oof = res[rule]['oof']
            chosen = [cfg_label(arm.configs[ci]) for ci in res[rule]['chosen']]
            print(f"  OOF合算[{rule}] seed={seed}: {fmt(oof, len(ds.ids), 126)} "
                  f"選択={chosen}")
        # 繰り返しCV
        rep = {r: dict(oofs=[], chosen=collections.Counter()) for r in rules}
        for s in range(repeats):
            rres, _ = arm.cv_once(fam, 100000 + s, rules)
            for rule in rules:
                rep[rule]['oofs'].append(rres[rule]['oof'])
                rep[rule]['chosen'].update(
                    cfg_label(arm.configs[ci]) for ci in rres[rule]['chosen'])
        arm_report = {}
        for rule in rules:
            oofs = rep[rule]['oofs']
            stats = {}
            for m in METRICS:
                vals = np.array([o[m] for o in oofs], dtype=float)
                stats[m] = dict(mean=float(vals.mean()), sd=float(vals.std()),
                                median=float(np.median(vals)))
            top = rep[rule]['chosen'].most_common(6)
            total_choices = sum(rep[rule]['chosen'].values())
            print(f"  繰り返しCV OOF平均[{rule}]: "
                  f"exact {stats['exact']['mean']:.1f}±{stats['exact']['sd']:.1f} "
                  f"対両側 {stats['both']['mean']:.1f}±{stats['both']['sd']:.1f} "
                  f"直し{stats['fix']['mean']:.1f}/壊し{stats['brk']['mean']:.1f} "
                  f"重み付き{stats['weighted']['mean']:+.1f}±{stats['weighted']['sd']:.1f} "
                  f"高い{stats['high']['mean']:.1f} 全部かな{stats['allkana']['mean']:.1f}")
            print(f"    選択頻度(全{total_choices}fold): " +
                  ", ".join(f"{c}×{n}" for c, n in top))
            arm_report[rule] = dict(
                oof_seed=res[rule]['oof'],
                oof_seed_chosen=[list(arm.configs[ci])
                                 for ci in res[rule]['chosen']],
                repeat_stats=stats,
                repeat_chosen=dict(rep[rule]['chosen']),
                insample_best=dict(
                    config=list(arm.configs[choose(arm.full, arm.configs, rule)]),
                    **arm.full[choose(arm.full, arm.configs, rule)]),
            )
        # LOFO（族1つ抜き）: 分割の偶然に依らない決定論的なOOF
        lofo_folds = [fam[k] for k in fam]
        lofo_res, _ = arm.cv_folds(lofo_folds, [[k] for k in fam], rules)
        for rule in rules:
            chosen = collections.Counter(
                cfg_label(arm.configs[ci]) for ci in lofo_res[rule]['chosen'])
            print(f"  LOFO OOF[{rule}]: {fmt(lofo_res[rule]['oof'], len(ds.ids), 126)} "
                  f"選択=" + ", ".join(f"{c}×{n}" for c, n in chosen.most_common()))
            arm_report[rule]['lofo_oof'] = lofo_res[rule]['oof']
            arm_report[rule]['lofo_chosen'] = dict(chosen)
        report[f'mp_cv_{label}'] = arm_report
        if label == 'latonly':
            report['mp_cv_latonly_detail'] = [
                dict(fold=r['fold'], families=r['families'],
                     n_pairs=r['n_pairs'], n_items=r['n_items'],
                     rules={rule: dict(config=list(v['config']),
                                       train=v['train'], val=v['val'])
                            for rule, v in r['rules'].items()})
                for r in detail]

    # ----- big転移 -----
    print("\n== big転移確認（4000件、左文脈なし、latonly無条件採用）")
    big = Dataset('big')
    big_base = totals(big.item_matrix([{i: big.base[i] for i in big.ids}]))[0]
    print(f"現行final: {fmt(big_base, len(big.ids))}")
    big_coefs = COEFS + COEFS_BIG_EXTRA
    b_configs, b_outs, b_margins = big.teacher('latonly', big_coefs)
    b_mat = big.item_matrix(b_outs)
    b_full = totals(b_mat)
    print("-- big曲線（dbias0）")
    for ci, cfg in enumerate(b_configs):
        if cfg[1] == 0.0:
            print(f"  {cfg_label(cfg)}: {fmt(b_full[ci], len(big.ids))}")
    report['big_full_latonly'] = [
        dict(config=list(cfg), **b_full[ci])
        for ci, cfg in enumerate(b_configs)]

    def big_at(coef, dbias=0.0):
        ci = b_configs.index((coef, dbias))
        return b_full[ci]

    # 最小対で選ばれた係数（in-sample最良とCV最頻）をbigへ
    picks = {}
    for rule in rules:
        ci = choose(lat.full, lat.configs, rule)
        picks[f'mp in-sample最良[{rule}]'] = lat.configs[ci]
        chosen = report['mp_cv_latonly'][rule]['repeat_chosen']
        # 最頻configを文字列から復元せず、lat.configs側で数え直す
        # （repeat_chosenのキーはcfg_label。対応表で引く）
        label_to_cfg = {cfg_label(c): c for c in lat.configs}
        picks[f'mp CV最頻[{rule}]'] = label_to_cfg[max(chosen, key=chosen.get)]
    picks['設定値'] = (CFG['cost_scale'], 0.0)
    picks['前回-0.40'] = (-0.40, 0.0)
    seen = {}
    for label, cfg in picks.items():
        m = big_at(*cfg)
        print(f"  {label} {cfg_label(cfg)} -> big: {fmt(m, len(big.ids))}")
        seen[label] = dict(config=list(cfg), **m)
    report['big_transfer_picks'] = seen

    # big自体のin-sample最良（診断用、係数範囲を拡張）
    for rule in ('weighted', 'exact'):
        # bothが無いのでweighted/exactのみ。tie-break用にboth=0を補う
        ms = [dict(m, both=0) for m in b_full]
        ci = choose(ms, b_configs, rule)
        print(f"  big in-sample最良[{rule}]（診断）: {cfg_label(b_configs[ci])} "
              f"{fmt(b_full[ci], len(big.ids))}")
        report[f'big_insample_best_{rule}'] = dict(
            config=list(b_configs[ci]), **b_full[ci])

    # bigへゲート方針も転移するか（mpで選ばれた係数+gate>0 / gate>=0.5）
    print("-- big ゲート転移（latonly）")
    gate_full = {}
    for gate in GATES:
        gm = big.item_matrix(b_outs, b_margins, gate)
        gate_full[gate] = totals(gm)
    for coef, dbias in ((CFG['cost_scale'], 0.0), (-0.30, 0.0),
                        (-0.35, 0.0), (-0.40, 0.0), (-0.45, CFG['draft_bias']),
                        (-0.60, 0.0), (-1.00, 0.0)):
        ci = b_configs.index((coef, dbias))
        for gate in ((0.0, True), (0.5, False), (1.0, False)):
            cfg = (coef, dbias, gate[0], gate[1])
            print(f"  {cfg_label(cfg)}: {fmt(gate_full[gate][ci], len(big.ids))}")
    report['big_gate'] = {
        f"{coef}/{dbias}/{gate}": gate_full[gate][b_configs.index((coef, dbias))]
        for coef, dbias in ((CFG['cost_scale'], 0.0), (-0.30, 0.0),
                            (-0.35, 0.0), (-0.40, 0.0),
                            (-0.45, CFG['draft_bias']), (-0.60, 0.0),
                            (-1.00, 0.0))
        for gate in GATES}
    # big自体のin-sample最良（ゲート込み、診断）
    all_gate_configs = [(c, d, g[0], g[1]) for g in GATES for c, d in b_configs]
    all_gate_full = [m for g in GATES for m in gate_full[g]]
    for rule in ('weighted', 'exact'):
        ms = [dict(m, both=0) for m in all_gate_full]
        ci = choose(ms, all_gate_configs, rule)
        print(f"  big in-sample最良[{rule}]（ゲート込み診断）: "
              f"{cfg_label(all_gate_configs[ci])} {fmt(all_gate_full[ci], len(big.ids))}")
        report[f'big_insample_best_gate_{rule}'] = dict(
            config=list(all_gate_configs[ci]), **all_gate_full[ci])

    # 読み長別（Exner max_reading=20）
    for lab, sel in (('読み<=20', [ni for ni, i in enumerate(big.ids)
                                    if len(big.rows[i]['reading']) <= 20]),
                     ('読み>20', [ni for ni, i in enumerate(big.ids)
                                   if len(big.rows[i]['reading']) > 20])):
        sel = np.array(sel)
        print(f"-- big [{lab} n={len(sel)}]")
        base_sub = {k: int(v[0, sel].sum()) for k, v in
                    big.item_matrix([{i: big.base[i] for i in big.ids}]).items()}
        print(f"  現行final: {fmt(base_sub, len(sel))}")
        for coef in (CFG['cost_scale'], -0.40, -0.60, -1.00):
            ci = b_configs.index((coef, 0.0))
            m = {k: int(v[ci, sel].sum()) for k, v in b_mat.items()}
            print(f"  {cfg_label(b_configs[ci])}: {fmt(m, len(sel))}")

    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, 'exner_cv.json')
    with open(path, 'w', encoding='utf-8') as fh:
        json.dump(report, fh, ensure_ascii=False, indent=1)
    print(f"\n{time.time()-t0:.0f}s -> {path}")


if __name__ == '__main__':
    main()
