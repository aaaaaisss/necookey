#!/usr/bin/env python3
"""接頭揺れ素性をE1原子判別器（s9+segチャンク、p>0.75）へ足す確認。

prefix_wobble_discriminator_shadow.py の続き。あちらは本番埋め込み重みと
同じ素性34のS9 chunk判別器（ラベル付き187件）で、こちらは現行E1
（e1_device_pool_shadow.py の s9原子+seg原子、素性67、wlogreg
壊し2倍+重なり重み、チャンク採用 p>0.75）への上乗せを見る。
揺れ素性の定義・主素性セットはあちらと同一（事前固定）:
  wobble_max / wobble_mean / alt_s / own_run / span_known
chunk の読み区間は古典最終タイリングから復元する。接頭Viterbiは
実機の打鍵ごと表示（並べ替え込み）とは別物である点は結論側で扱う。
影評価のみ、既定挙動不変、報告用80対不使用、原文不出力。

評価（同一foldで対比較）:
  - 文/対単位 5-fold seed0-4、読み単位・chunk表記対単位 seed0-2 の
    AUC差（base / base+主素性 / base+wobble_maxのみ）。
  - データセット外汎化 big→mp / mp→big（AUC、p>0.75原子重み付き）。
  - 採用ゲート p>0.75（感度 p>0.5）: e1.chunk_out_item そのままで
    big/mp の exact/誤/全部かな/直し/壊し/壊し2倍、mp対両側。
  - --three-class: seed0-2 p>0.75 出力の三分類（許容/安い/高い/
    全部かな別枚）。e1_adoption_threeclass_shadow と同じ
    GROUP_MODE=bunsetsu / rank_mode=delta。

使い方: prefix_wobble_e1_shadow.py [--three-class]
  --three-class-fast: 文/対seed0-2だけ回して三分類を出す短縮版
"""
import collections
import hashlib
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
import numpy as np
import e1_device_pool_shadow as e1
from ev2 import nfkc
from lattice_teacher_shadow import is_exact, is_lenient
from minimal_pairs import kana_kind
from prefix_stability_shadow import auc
from prefix_wobble_discriminator_shadow import PRIMARY, load_wobble
from s9_discriminator import predict

T0 = time.time()


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def pos_arrays(wob):
    """位置ごとの alt_s 最大 / own_run 最小を前計算する。"""
    n = wob['n']
    alt_at = [0] * n
    for s, e, v in wob['alt']:
        for pos in range(s, min(e, n)):
            if v > alt_at[pos]:
                alt_at[pos] = v
    own_at = [10 ** 9] * n
    for s, e, v in wob['own']:
        for pos in range(s, min(e, n)):
            if v < own_at[pos]:
                own_at[pos] = v
    return alt_at, own_at


def atom_primary(atom, wob, arrays):
    if wob is None or not wob['surf_spans']:
        return [0.0] * len(PRIMARY)
    i1, i2 = atom['i1'], atom['i2']
    hit = [(s, e) for a, b, s, e in wob['surf_spans']
           if a < max(i2, i1 + 1) and i1 < b]
    if not hit:
        return [0.0] * len(PRIMARY)
    rs, re_ = hit[0][0], hit[-1][1]
    wp = wob['wobble_pos'][rs:re_]
    alt_at, own_at = arrays
    return [float(max(wp or [0])), sum(wp) / max(len(wp), 1),
            float(max(alt_at[rs:re_] or [0])),
            float(min(own_at[rs:re_] or [0])), 1.0]


def fold_array(keys, seed):
    out = []
    for key in keys:
        h = hashlib.md5(f'{seed}:{key}'.encode()).hexdigest()
        out.append(int(h[:8], 16) % 5)
    return np.array(out)


def cv_probs_all(atoms, X, folds):
    """全原子のOOF確率。学習はラベル付き・非保護のみ（e1.cv_probsと同条件）。"""
    probs = np.zeros(len(atoms))
    lab_mask = np.array([a['label'] >= 0 and not a['protected']
                         for a in atoms])
    y_all = np.array([a['label'] for a in atoms], dtype=float)
    for k in range(5):
        tr_idx = np.where(lab_mask & (folds != k))[0]
        te_idx = np.where(folds == k)[0]
        train_entries = [atoms[i] for i in tr_idx]
        weights = e1.overlap_weights(train_entries)
        model = e1.train_weighted_logreg(X[tr_idx], y_all[tr_idx], weights)
        probs[te_idx] = predict(model, X[te_idx])
    return probs


def sentence_eval(data, atoms, probs, th):
    abi = collections.defaultdict(list)
    prob_by_id = {}
    for a, p in zip(atoms, probs):
        abi[(a['dataset'], a['id'])].append(a)
        prob_by_id[id(a)] = float(p)
    result = {}
    for name, items in data.items():
        exact = err = allkana = fix = brk = 0
        outs = {}
        for i, it in items.items():
            out, _ = e1.chunk_out_item(it, abi.get((name, i), []),
                                       prob_by_id, th)
            outs[i] = out
            exp = it['row']['exp']
            if is_exact(out, exp):
                exact += 1
            elif not is_lenient(out, exp):
                err += 1
            if kana_kind(out, exp) == 'all':
                allkana += 1
            if nfkc(out) != nfkc(it['base']):
                b_ok = is_lenient(it['base'], exp)
                o_ok = is_lenient(out, exp)
                fix += o_ok and not b_ok
                brk += b_ok and not o_ok
        both = None
        if name == 'mp':
            pairs = collections.defaultdict(list)
            for i, it in items.items():
                pairs[it['group']].append(is_exact(outs[i], it['row']['exp']))
            both = sum(1 for v in pairs.values() if all(v))
        result[name] = dict(exact=exact, err=err, allkana=allkana, fix=fix,
                            brk=brk, weighted=fix - 2 * brk, both=both,
                            outs=outs)
    return result


def main():
    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    log('E1データ読み込み完了')
    _, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    atoms = s9_atoms + seg_atoms
    log(f'原子 s9={len(s9_atoms)} seg={len(seg_atoms)}')

    for name, items in data.items():
        rows = {i: dict(reading=it['row']['reading'])
                for i, it in items.items()}
        pool = {i: dict(final=it['base']) for i, it in items.items()}
        wob = load_wobble(name, rows, pool)
        arrays = {i: pos_arrays(w) if w else None for i, w in wob.items()}
        for a in atoms:
            if a['dataset'] == name:
                a['primary'] = atom_primary(a, wob.get(a['id']),
                                            arrays.get(a['id']))
    lab = [a for a in atoms if a['label'] >= 0 and not a['protected']]
    y_lab = np.array([a['label'] for a in lab], dtype=float)
    print(f'\nラベル付き原子={len(lab)} fix={int(y_lab.sum())} '
          f'break={int(len(y_lab) - y_lab.sum())} '
          f'読み区間復元 {int(sum(a["primary"][4] for a in lab))}/{len(lab)}')
    for name, items in data.items():
        exact = sum(is_exact(it['base'], it['row']['exp'])
                    for it in items.values())
        err = sum(not is_lenient(it['base'], it['row']['exp'])
                  for it in items.values())
        print(f'  {name} 古典 exact{exact} 誤{err} /{len(items)}')
    print('主素性単独AUC（ラベル=fix、ラベル付き原子）')
    X_pri_lab = np.array([a['primary'] for a in lab], dtype=float)
    for j, nm in enumerate(PRIMARY):
        print(f'  {nm}: {auc(list(X_pri_lab[:, j]), list(y_lab)):.3f}')

    X_base = np.array([a['feats'] for a in atoms], dtype=float)
    X_pri = np.array([a['primary'] for a in atoms], dtype=float)
    conditions = [
        ('base', X_base),
        ('base+主素性', np.hstack([X_base, X_pri])),
        ('base+wobble_max', np.hstack([X_base, X_pri[:, [0, 4]]])),
    ]
    lab_idx = np.array([i for i, a in enumerate(atoms)
                        if a['label'] >= 0 and not a['protected']])

    fast = '--three-class-fast' in sys.argv
    groupings = {
        '文/対単位': ([f"{a['dataset']}:{a['group']}" for a in atoms],
                      range(3) if fast else range(5)),
    }
    if not fast:
        groupings['読み単位'] = (
            [data[a['dataset']][a['id']]['row']['reading'] for a in atoms],
            range(3))
        groupings['chunk表記対単位'] = (
            [f"{a['c_chunk']}\t{a['t_chunk']}" for a in atoms], range(3))
    oof_store = {}  # (条件, seed) -> 全原子probs（文/対単位のみ）
    for gname, (keys, seeds) in groupings.items():
        print(f'\n== CV {gname} 5-fold seed{seeds.start}-{seeds.stop - 1}')
        aucs = {label: [] for label, _ in conditions}
        for seed in seeds:
            folds = fold_array(keys, seed)
            for label, X in conditions:
                probs = cv_probs_all(atoms, X, folds)
                aucs[label].append(auc(list(probs[lab_idx]), list(y_lab)))
                if gname == '文/対単位':
                    oof_store[(label, seed)] = probs
            log(f'{gname} seed{seed} 完了')
        base_a = np.array(aucs['base'])
        for label, _ in conditions:
            a = np.array(aucs[label])
            if label == 'base':
                print(f'  {label}: AUC {a.mean():.4f}±{a.std():.4f}')
            else:
                d = a - base_a
                print(f'  {label}: AUC {a.mean():.4f}±{a.std():.4f} '
                      f'差 {d.mean():+.4f}±{d.std():.4f} '
                      f'勝ち{int((d > 0).sum())}/{len(d)}seed')

    if fast:
        three_class(data, atoms, oof_store)
        log('完了（fast）')
        return
    print('\n== データセット外汎化（単一split）')
    for train_name, test_name in (('big', 'mp'), ('mp', 'big')):
        tr = np.array([a['dataset'] == train_name and a['label'] >= 0
                       and not a['protected'] for a in atoms])
        te_lab = np.array([a['dataset'] == test_name and a['label'] >= 0
                           and not a['protected'] for a in atoms])
        y_all = np.array([a['label'] for a in atoms], dtype=float)
        weights = e1.overlap_weights([atoms[i] for i in np.where(tr)[0]])
        for label, X in conditions:
            model = e1.train_weighted_logreg(X[tr], y_all[tr], weights)
            p = predict(model, X[te_lab])
            sel = p > 0.75
            fix = int(y_all[te_lab][sel].sum())
            brk = int(sel.sum()) - fix
            print(f'  {train_name}→{test_name} {label}: '
                  f'AUC {auc(list(p), list(y_all[te_lab])):.4f} '
                  f'原子採用{int(sel.sum())} fix{fix} break{brk} '
                  f'重み付き{fix - 2 * brk:+d}')

    print('\n== 採用ゲート（文/対単位CV seed0-4、平均±sd、chunk採用）')
    for label, _ in conditions:
        for th in (0.75, 0.5):
            agg = collections.defaultdict(list)
            for seed in range(5):
                res = sentence_eval(data, atoms, oof_store[(label, seed)], th)
                for name in ('big', 'mp'):
                    for key in ('exact', 'err', 'allkana', 'fix', 'brk',
                                'weighted'):
                        agg[f'{name}_{key}'].append(res[name][key])
                    if res[name]['both'] is not None:
                        agg['mp_both'].append(res[name]['both'])
            def ms(key):
                v = np.array(agg[key], dtype=float)
                return f'{v.mean():.1f}±{v.std():.1f}'
            print(f'  {label} p>{th}: big exact{ms("big_exact")} '
                  f'誤{ms("big_err")} 全部かな{ms("big_allkana")} '
                  f'直し{ms("big_fix")} 壊し{ms("big_brk")} '
                  f'重み付き{ms("big_weighted")} | mp exact{ms("mp_exact")} '
                  f'誤{ms("mp_err")} 全部かな{ms("mp_allkana")} '
                  f'直し{ms("mp_fix")} 壊し{ms("mp_brk")} '
                  f'重み付き{ms("mp_weighted")} 対両側{ms("mp_both")}/126')

    # 全データ学習の主素性係数
    tr = lab_idx
    weights = e1.overlap_weights([atoms[i] for i in tr])
    X_full = np.hstack([X_base, X_pri])
    w, b, mu, sd = e1.train_weighted_logreg(
        X_full[tr], np.array([atoms[i]['label'] for i in tr], dtype=float),
        weights)
    print('\n全データ学習 base+主素性 の主素性係数（標準化後）')
    for nm, coef in zip(PRIMARY, w[X_base.shape[1]:]):
        print(f'  {nm}: {coef:+.3f}')

    if '--three-class' in sys.argv:
        three_class(data, atoms, oof_store)
    log('完了')


def three_class(data, atoms, oof_store):
    import chip_cost_shadow as ccmod
    from chip_cost_shadow import ChipCost, load_items
    from three_class_shadow import Classifier
    ccmod.GROUP_MODE = 'bunsetsu'
    ChipCost.rank_mode = 'delta'
    print('\n== 三分類（p>0.75、seed0-2平均。exact/許容/安い/高い/全部かな別枚）')
    for name, items in data.items():
        clf = Classifier(name, load_items(name))
        variants = [('古典', [{i: it['base'] for i, it in items.items()}] * 3)]
        for label in ('base', 'base+主素性', 'base+wobble_max'):
            variants.append((label, [
                sentence_eval(data, atoms, oof_store[(label, seed)],
                              0.75)[name]['outs']
                for seed in range(3)]))
        for label, outs_list in variants:
            agg = collections.defaultdict(list)
            for outs in outs_list:
                tot = collections.Counter(r['main'] for r in clf.rows(outs))
                for key in ('exact', '許容', '安い', '高い', '全部かな'):
                    agg[key].append(tot[key])
            cells = ' '.join(f'{key}{np.mean(agg[key]):.1f}'
                             for key in ('exact', '許容', '安い', '高い',
                                         '全部かな'))
            print(f'  {name} {label}: {cells} /{len(items)}')
        log(f'三分類 {name} 完了')


if __name__ == '__main__':
    main()
