#!/usr/bin/env python3
"""接頭揺れ素性を既存チャンク判別器へ足す上乗せ確認（案E続き、2026-12-29）。

prefix_stability_shadow.py で「戻す規則は不採用、揺れは素性として
CV AUC +0.01前後」と出たが、あれは素朴な既存素性（マージン・長さ・位置）
への追加だった。ここでは本番重みと同じ学習条件
（s9_discriminator.py extract、pool200 big4000＋最小対調整用252、
素性34、壊し2倍重み、報告用80対不使用）へ、chunk局所の揺れ素性を
足したときの上乗せを、過適合に厳しい形で再確認する。影評価のみ、
既定挙動は変えない。原文は出力しない（集計のみ）。

揺れ素性の定義（接頭Viterbi P_k、prefix_stability_shadow と同じ。
実機の打鍵ごと表示＝並べ替え込みとは別物である点は結論側で扱う）:
  chunk の読み区間は古典最終表記のラティスタイリングから復元する
  （本番 evaluate の mark.start/end に相当。タイリング不可は
  span_known=0 で素性0）。
  主素性（事前固定、これで投入可否を判定）:
    wobble_max / wobble_mean : 区間内位置の揺れ（P_k で区間が変わった回数）
    alt_s                    : 区間と重なる安定代替区間（最終ラティス1位に
                               無い）の s_d（d=2）の最大
    own_run                  : 区間と重なる最終ラティス区間の run 長の最小
    span_known               : 読み区間が復元できたか
  探索素性（判定には使わない、別枠で報告）:
    s_prefix_s / c_prefix_s  : S9表記／古典表記と一致する接頭区間の
                               s_d（d=2）最大とその差
    sent_wobble_max/mean, sent_alt_s, sent_own_run_min : 文レベル

評価:
  - 繰り返し5-fold CV seed0-9、同一foldで base と base+主素性を対比較
    （AUC差の平均±sd・勝ちseed数）。fold単位は (1)文/対 (2)読み
    （同じ読みを train/test に割らない）(3)chunk表記対 (c,s)。
  - データセット外汎化: big学習→mp評価、mp学習→big評価。
  - 置換 sanity: 主素性を文単位でシャッフルすると上乗せが消えるか。
  - 採用ゲート p>0.75（感度 p>=0.5）: chunk直し/壊し/壊し2倍、
    文単位 big/mp の exact/誤/全部かな/直し/壊し/重み付き、mp対両側。
    適用はラベル付きchunkのみ（既存 s9_discriminator 経路と同じ。
    neutral chunk は適用しない）。
  - --three-class: seed0-2 の p>0.75 出力に三分類（許容/安い/高い/
    全部かな別枚）を付ける（chip_cost measure、重いので任意）。

使い方: prefix_wobble_discriminator_shadow.py [--three-class]
"""
import collections
import math
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
import numpy as np
from chunk_diff_shadow import classical_tiling
from ev2 import nfkc
from lattice_teacher_shadow import SETS
from prefix_stability_shadow import Sentence, auc, load_conn
from s9_discriminator import (FEAT_NAMES, extract, load_segment_records,
                              predict, train_logreg)
from s9_verify import TOOLS, fix_break, load_big, load_mp, load_pool, load_s9, metrics

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


DATASETS = {
    'big': dict(rows=load_big, has_context=False),
    'mp': dict(rows=load_mp, has_context=True),
}

PRIMARY = ['wobble_max', 'wobble_mean', 'alt_s', 'own_run', 'span_known']
EXPLOR = ['s_prefix_s', 'c_prefix_s', 'prefix_s_diff',
          'sent_wobble_max', 'sent_wobble_mean', 'sent_alt_s',
          'sent_own_run_min']


def sentence_wobble(nodes, conn, reading, final):
    """1文分の揺れ材料。作れなければ None。"""
    n = len(reading)
    obj = Sentence(nodes, conn, n)
    prefixes = {}
    for k in range(2, n + 1):
        p = obj.prefix_path(k)
        if p is not None:
            prefixes[k] = p
    if n not in prefixes:
        return None
    lat_segs = prefixes[n]
    seg_ks = collections.defaultdict(list)
    for k in sorted(prefixes):
        for seg in prefixes[k]:
            seg_ks[seg].append(k)
    runs = []  # (seg, run_start, last_k)
    for seg, ks in seg_ks.items():
        start = prev_k = ks[0]
        for k in ks[1:] + [None]:
            if k is None or k != prev_k + 1:
                runs.append((seg, start, prev_k))
                start = k
            prev_k = k if k is not None else prev_k

    def s_d(seg, run_start, last_k, d=2):
        return max(0, last_k - max(run_start, seg[1] + d - 1) + 1)

    lat_set = set(lat_segs)
    alt = [(seg[0], seg[1], s_d(seg, rs, lk))
           for seg, rs, lk in runs if seg not in lat_set]
    own = []
    for seg in lat_segs:
        own.append((seg[0], seg[1],
                    max([lk - rs + 1 for sg, rs, lk in runs
                         if sg == seg and lk == n] or [0])))
    # 表記一致の接頭安定度（探索用）: (surf) -> [(s,e,s_d2)]
    surf_runs = collections.defaultdict(list)
    for seg, rs, lk in runs:
        surf_runs[nfkc(seg[2])].append((seg[0], seg[1], s_d(seg, rs, lk)))

    wobble_pos = [0] * n
    for pos in range(n):
        seq = []
        for k in range(max(2, pos + 1), n + 1):
            if k not in prefixes:
                continue
            seg = next((sg for sg in prefixes[k]
                        if sg[0] <= pos < sg[1]), None)
            if seg is not None:
                seq.append(seg)
        wobble_pos[pos] = sum(1 for a, b in zip(seq, seq[1:]) if a != b)

    # 古典最終のタイリング → 表記位置から読み区間への写像
    edges_d = {}
    for s, e, surf, cost, l, r in nodes:
        key = (s, e, surf)
        if key not in edges_d or cost < edges_d[key]:
            edges_d[key] = cost
    edges = sorted(edges_d)
    tiling = classical_tiling(reading, final, edges,
                              [edges_d[e] for e in edges])
    surf_spans = None  # [(surf_start, surf_end, read_start, read_end)]
    if tiling is not None:
        surf_spans = []
        pos = 0
        for s, e, surf in tiling:
            w = len(nfkc(surf))
            surf_spans.append((pos, pos + w, s, e))
            pos += w
        if pos != len(nfkc(final)):
            surf_spans = None
    return dict(n=n, wobble_pos=wobble_pos, alt=alt, own=own,
                surf_runs=surf_runs, surf_spans=surf_spans,
                sent_wobble_max=max(wobble_pos or [0]),
                sent_wobble_mean=sum(wobble_pos) / max(n, 1),
                sent_alt_s=max([a[2] for a in alt] or [0]),
                sent_own_run_min=min([o[2] for o in own] or [0]))


def load_wobble(name, rows, pool):
    lat_path = SETS[name]['lattice']
    conn, _ = load_conn(lat_path.replace('.lattice.tsv', '.conn.tsv'))
    out = {}
    cur_id, cur_nodes = None, []

    def flush(i, nodes):
        if i in rows:
            out[i] = sentence_wobble(nodes, conn, rows[i]['reading'],
                                     pool[i]['final'])

    for line in open(lat_path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 11:
            continue
        if cur_id is not None and f[0] != cur_id:
            flush(cur_id, cur_nodes)
            cur_nodes = []
        cur_id = f[0]
        if f[9] not in ('BOS', 'EOS'):
            cur_nodes.append((int(f[1]), int(f[2]), f[4], int(f[5]),
                              int(f[6]), int(f[7])))
    if cur_id is not None:
        flush(cur_id, cur_nodes)
    ok = sum(1 for v in out.values() if v is not None)
    tile = sum(1 for v in out.values() if v and v['surf_spans'])
    log(f'{name}: 揺れ材料 {ok}/{len(rows)} タイリング可 {tile}')
    return out


def chunk_feats(it, wob):
    """(主素性, 探索素性) を返す。wob が無ければ全部0。"""
    if wob is None:
        return [0.0] * len(PRIMARY), [0.0] * len(EXPLOR)
    # 表記位置 i1:i2 → 読み区間（NFKC長が変わる文は近似としてそのまま使う）
    rs = re_ = None
    if wob['surf_spans']:
        hit = [(s, e) for a, b, s, e in wob['surf_spans']
               if a < max(it['i2'], it['i1'] + 1) and it['i1'] < b]
        if hit:
            rs, re_ = hit[0][0], hit[-1][1]
    if rs is None:
        primary = [0.0, 0.0, 0.0, 0.0, 0.0]
        s_pre = c_pre = 0
    else:
        wp = wob['wobble_pos'][rs:re_]
        alt_s = max([v for s, e, v in wob['alt']
                     if s < re_ and rs < e] or [0])
        own_run = min([v for s, e, v in wob['own']
                       if s < re_ and rs < e] or [0])
        primary = [float(max(wp or [0])),
                   sum(wp) / max(len(wp), 1),
                   float(alt_s), float(own_run), 1.0]

        def surf_s(chunk):
            if not chunk:
                return 0
            return max([v for s, e, v in wob['surf_runs'].get(nfkc(chunk), [])
                        if s < re_ and rs < e] or [0])
        s_pre, c_pre = surf_s(it['s_chunk']), surf_s(it['c_chunk'])
    explor = [float(s_pre), float(c_pre), float(s_pre - c_pre),
              float(wob['sent_wobble_max']), wob['sent_wobble_mean'],
              float(wob['sent_alt_s']), float(wob['sent_own_run_min'])]
    return primary, explor


def run_cv(X, y, fold_of_item):
    oof = np.zeros(len(y))
    for k in range(5):
        tr = fold_of_item != k
        oof[~tr] = predict(train_logreg(X[tr], y[tr]), X[~tr])
    return oof


def fold_assignment(groups, seed):
    uniq = sorted(set(groups))
    np.random.RandomState(seed).shuffle(uniq)
    fold_of = {g: k % 5 for k, g in enumerate(uniq)}
    return np.array([fold_of[g] for g in groups])


def sentence_outs(name, rows, pool, lab, probs, th, strict=True):
    base = {i: pool[i]['final'] for i in rows}
    outs = dict(base)
    sel = [(it, p) for it, p in zip(lab, probs)
           if it['dataset'] == name and (p > th if strict else p >= th)]
    for it, _ in sorted(sel, key=lambda z: -z[0]['i1']):
        cur = outs[it['id']]
        if cur[it['i1']:it['i2']] == it['c_chunk']:
            outs[it['id']] = cur[:it['i1']] + it['s_chunk'] + cur[it['i2']:]
    return base, outs


def sentence_metrics(name, rows, pool, lab, probs, th, strict=True):
    base, outs = sentence_outs(name, rows, pool, lab, probs, th, strict)
    exact, err, allkana, high = metrics(rows, outs, pool)
    fix, brk, _ = fix_break(rows, base, outs)
    both = None
    if name == 'mp':
        pairs = collections.defaultdict(list)
        for i, r in rows.items():
            pairs[r['pair']].append(nfkc(outs[i]) in {nfkc(x) for x in r['exp']})
        both = sum(1 for v in pairs.values() if all(v))
    return dict(exact=exact, err=err, allkana=allkana, high=high,
                fix=fix, brk=brk, weighted=fix - 2 * brk, both=both,
                outs=outs)


def gate_counts(lab, probs, th, strict=True):
    sel = [(it, p) for it, p in zip(lab, probs)
           if (p > th if strict else p >= th)]
    fix = sum(it['label'] for it, _ in sel)
    brk = len(sel) - fix
    return len(sel), fix, brk, fix - 2 * brk


def main():
    items, datasets = [], {}
    for name, cfg in DATASETS.items():
        rows = cfg['rows']()
        pool = load_pool(SETS[name]['pool'])
        wob = load_wobble(name, rows, pool)
        got = extract(rows, pool, load_segment_records(SETS[name]['segments']),
                      load_s9(SETS[name]['s9']), cfg['has_context'], name)
        for it in got:
            it['primary'], it['explor'] = chunk_feats(it, wob.get(it['id']))
        items += got
        datasets[name] = (rows, pool)
        log(f'{name}: chunk={len(got)}')
    lab = [it for it in items if it['label'] >= 0 and not it['protected']]
    y = np.array([it['label'] for it in lab], dtype=float)
    X_base = np.array([it['feats'] for it in lab], dtype=float)
    X_pri = np.array([it['primary'] for it in lab], dtype=float)
    X_exp = np.array([it['explor'] for it in lab], dtype=float)
    print(f'\nラベル付きchunk={len(lab)} fix={int(y.sum())} '
          f'break={int(len(y) - y.sum())} '
          f'neutral={sum(1 for it in items if it["label"] < 0)} '
          f'保護={sum(1 for it in items if it["protected"])}')
    for name in DATASETS:
        sub = [it for it in lab if it['dataset'] == name]
        known = sum(it['primary'][4] for it in sub)
        print(f'  {name}: chunk={len(sub)} fix={sum(it["label"] for it in sub)} '
              f'break={sum(1 - it["label"] for it in sub)} '
              f'読み区間復元 {int(known)}/{len(sub)}')
        rows, pool = datasets[name]
        base = {i: pool[i]['final'] for i in rows}
        print(f'  {name} 古典 exact/誤/全部かな化/高い={metrics(rows, base, pool)}'
              f' /{len(rows)}')

    # 主素性単独AUC（fix=1 方向。own_run は逆向きが期待）
    print('\n主素性単独AUC（ラベル=fix）')
    for j, nm in enumerate(PRIMARY):
        print(f'  {nm}: {auc(list(X_pri[:, j]), list(y)):.3f}')

    conditions = [
        ('base', X_base),
        ('base+主素性', np.hstack([X_base, X_pri])),
        ('base+主+探索', np.hstack([X_base, X_pri, X_exp])),
        ('base+探索のみ', np.hstack([X_base, X_exp])),
    ]
    # 単独追加の切り分け（主素性のみ、span_known は常に同伴）
    for j, nm in enumerate(PRIMARY[:-1]):
        conditions.append((f'base+{nm}',
                           np.hstack([X_base, X_pri[:, [j, 4]]])))

    groupings = {
        '文/対単位': [f"{it['dataset']}:{it['group']}" for it in lab],
        '読み単位': [it['reading'] for it in lab],
        'chunk表記対単位': [f"{it['c_chunk']}\t{it['s_chunk']}" for it in lab],
    }
    # 対比較のため seed ごとの OOF を保持（文/対単位のみ、ゲート評価用）
    oof_store = {}
    for gname, groups in groupings.items():
        seeds = range(10) if gname != 'chunk表記対単位' else range(5)
        print(f'\n== CV {gname} 5-fold seed{seeds.start}-{seeds.stop - 1}'
              f'（グループ数{len(set(groups))}）')
        aucs = {label: [] for label, _ in conditions}
        for seed in seeds:
            folds = fold_assignment(groups, seed)
            for label, X in conditions:
                oof = run_cv(X, y, folds)
                aucs[label].append(auc(list(oof), list(y)))
                if gname == '文/対単位':
                    oof_store[(label, seed)] = oof
        base_a = np.array(aucs['base'])
        for label, _ in conditions:
            a = np.array(aucs[label])
            if label == 'base':
                print(f'  {label}: AUC {a.mean():.4f}±{a.std():.4f}')
            else:
                d = a - base_a
                print(f'  {label}: AUC {a.mean():.4f}±{a.std():.4f} '
                      f'差 {d.mean():+.4f}±{d.std():.4f} 勝ち{int((d > 0).sum())}'
                      f'/{len(d)}seed')

    # データセット外汎化
    print('\n== データセット外汎化（単一split、AUCとp>0.75 chunk重み付き）')
    for train_name, test_name in (('big', 'mp'), ('mp', 'big')):
        tr = np.array([it['dataset'] == train_name for it in lab])
        for label, X in conditions[:3]:
            p = predict(train_logreg(X[tr], y[tr]), X[~tr])
            sel = p > 0.75
            fix = int(y[~tr][sel].sum()); brk = int(sel.sum()) - fix
            print(f'  {train_name}→{test_name} {label}: '
                  f'AUC {auc(list(p), list(y[~tr])):.4f} '
                  f'採用{int(sel.sum())} fix{fix} break{brk} '
                  f'重み付き{fix - 2 * brk:+d}')

    # 置換 sanity: 主素性を文単位でシャッフル（seed0 fold固定、置換5回）
    print('\n== 置換sanity（主素性を文/対単位でシャッフル、文/対fold seed0）')
    folds = fold_assignment(groupings['文/対単位'], 0)
    base_auc = auc(list(oof_store[('base', 0)]), list(y))
    unit_of = {}
    for idx, it in enumerate(lab):
        unit_of.setdefault(f"{it['dataset']}:{it['id']}", []).append(idx)
    units = sorted(unit_of)
    for perm in range(5):
        rng = np.random.RandomState(100 + perm)
        shuffled = X_pri.copy()
        src = units[:]
        rng.shuffle(src)
        # 文の主素性ベクトル列を丸ごと別文へ（chunk数が違う文は先頭を繰り返し）
        for dst_u, src_u in zip(units, src):
            src_rows = X_pri[unit_of[src_u]]
            for t, idx in enumerate(unit_of[dst_u]):
                shuffled[idx] = src_rows[min(t, len(src_rows) - 1)]
        oof = run_cv(np.hstack([X_base, shuffled]), y, folds)
        print(f'  置換{perm}: AUC {auc(list(oof), list(y)):.4f} '
              f'差 {auc(list(oof), list(y)) - base_auc:+.4f}（base {base_auc:.4f}）')

    # 採用ゲート（文/対単位 CV、seed0-9 平均±sd）
    print('\n== 採用ゲート（文/対単位CV seed0-9、平均±sd）')
    for label in ('base', 'base+主素性', 'base+wobble_max', 'base+主+探索'):
        for th, strict in ((0.75, True), (0.5, False)):
            agg = collections.defaultdict(list)
            for seed in range(10):
                probs = oof_store[(label, seed)]
                n_sel, fix, brk, w = gate_counts(lab, probs, th, strict)
                agg['chunk_n'].append(n_sel); agg['chunk_fix'].append(fix)
                agg['chunk_brk'].append(brk); agg['chunk_w'].append(w)
                for name, (rows, pool) in datasets.items():
                    m = sentence_metrics(name, rows, pool, lab, probs,
                                         th, strict)
                    for key in ('exact', 'err', 'allkana', 'fix', 'brk',
                                'weighted'):
                        agg[f'{name}_{key}'].append(m[key])
                    if m['both'] is not None:
                        agg['mp_both'].append(m['both'])
            def ms(key):
                v = np.array(agg[key], dtype=float)
                return f'{v.mean():.1f}±{v.std():.1f}'
            gate = 'p>0.75' if strict else 'p>=0.5'
            print(f'  {label} {gate}: chunk採用{ms("chunk_n")} '
                  f'fix{ms("chunk_fix")} break{ms("chunk_brk")} '
                  f'重み付き{ms("chunk_w")} | '
                  f'big exact{ms("big_exact")} 誤{ms("big_err")} '
                  f'全部かな{ms("big_allkana")} 直し{ms("big_fix")} '
                  f'壊し{ms("big_brk")} 重み付き{ms("big_weighted")} | '
                  f'mp exact{ms("mp_exact")} 誤{ms("mp_err")} '
                  f'全部かな{ms("mp_allkana")} 直し{ms("mp_fix")} '
                  f'壊し{ms("mp_brk")} 重み付き{ms("mp_weighted")} '
                  f'対両側{ms("mp_both")}/126')

    # 全データ学習の主素性係数（符号確認）
    X_full = np.hstack([X_base, X_pri])
    w, b, mu, sd = train_logreg(X_full, y)
    print('\n全データ学習 base+主素性 の主素性係数（標準化後）')
    for nm, coef in zip(PRIMARY, w[len(FEAT_NAMES):]):
        print(f'  {nm}: {coef:+.3f}')

    if '--three-class' in sys.argv:
        three_class(datasets, lab, oof_store)
    log('完了')


def three_class(datasets, lab, oof_store):
    """seed0-2、p>0.75 出力の三分類（big/mp別、平均）。"""
    from chip_cost_shadow import load_items
    from three_class_shadow import Classifier
    print('\n== 三分類（p>0.75、seed0-2平均。exact/許容/安い/高い/全部かな別枚）')
    for name, (rows, pool) in datasets.items():
        clf = Classifier(name, load_items(name))
        base = {i: pool[i]['final'] for i in rows}
        variants = [('古典', [base] * 3)]
        for label in ('base', 'base+主素性', 'base+wobble_max'):
            variants.append((label, [
                sentence_outs(name, rows, pool, lab,
                              oof_store[(label, seed)], 0.75, True)[1]
                for seed in range(3)]))
        for label, outs_list in variants:
            agg = collections.defaultdict(list)
            for outs in outs_list:
                tot = collections.Counter(r['main'] for r in clf.rows(outs))
                for key in ('exact', '許容', '安い', '高い', '全部かな'):
                    agg[key].append(tot[key])
            cells = ' '.join(
                f'{key}{np.mean(agg[key]):.1f}' for key in
                ('exact', '許容', '安い', '高い', '全部かな'))
            print(f'  {name} {label}: {cells} /{len(rows)}')
        log(f'三分類 {name} 完了')


if __name__ == '__main__':
    main()
