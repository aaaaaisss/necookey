#!/usr/bin/env python3
"""E1採用条件の独立seed追試＋文脈条件付き仮説の形（2026-12-29）。

【実行時点の定義（2026-12-29、並行更新中の作業ツリー版）】
chip_cost_shadow.py / three_class_shadow.py の現行定義で測る。
旧定義（seed0-2で報告された数字）とは混ぜないこと。実行時に両ファイルの
md5を出力するので、定義が後で変わったらこの数字の出所を特定できる。

  高い: absent（正解がチップ候補に無く打ち直し・登録が要る）／
        区切り操作1以上／下段順位25以上／推定手数9以上 のいずれか。
        区切り操作は1回=2手（ハンドル精密操作+再変換確認）。
        下段順位の検索罰は1画面表示数（既定6件、NK_CHIP_VISIBLE_RANK）
        基準: <=6で+0、<=12で+1、<=24で+2、<=80で+4、それ以上+6。
        間違ったチップは選択+下段選択で2手。
        本物のチップ書き出し（.chips.tsv）があれば古典1位は実物を使い、
        無ければ文節チップ近似+順位帯推定（delta）に落とす。
  安い: 高い条件に当たらない誤り（区切り操作なしで手数4以下、
        および手数5-8だけの中くらい。区切りを含むものは高い側）。
  許容: 表記ゆれと、部分かなのうち助詞・送り仮名・副詞・助動詞のかな化。
        名詞・動詞語幹のかな化は許容に入れず安い/高い側で手数分類。
  全部かな: 主分類の安い/高いに入れず別枚（exact+許容+安い+高い
        +全部かな = 全件）。安い+高いにも含めない。
  直し/壊し: lenient判定の変化（古典比）の生件数。重み付き=直し-2*壊し。

【追試】独立seed10-14（5-fold CV、big+mp合算学習、判別器はE1現行固定）で
  E1現行          : s9+segチャンク p>0.75（両出典とも）
  seg>0.6         : s9原子 p>0.75、seg原子 p>0.6
  ハイブリッド    : S9文全体margin>=2000ならS9文全体、未満はE1現行
  組合せ          : margin>=2000ならS9文全体、未満はseg>0.6チャンク
を big（左文脈なし）/ mp（最小対、文脈ありS9）別に、三分類+全部かな
+直し/壊し+重み付きで測り、E1現行との差分をseed対応で出す。

【文脈条件付き仮説の形】bigは現行のまま、mpだけseg>0.6（または組合せ）に
した場合の big+mp 合算（安い+高い・重み付き等）を、全現行合算と比べる。
注意: big/mpの違いは文脈の有無だけではない（データセットの性質・件数・
文の作りが違う）ため、「文脈があるときだけ効く」とはこの比較だけでは
言えない。交絡したままの合算である。

報告用80対は使わない。原文は出力しない（集計のみ）。既定挙動は変えない。
再推論なし（既存キャッシュのみ）。

使い方: e1_context_adoption_shadow.py
"""
import hashlib
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                '..', 'eval_border'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import e1_device_pool_shadow as e1
from e1_adoption_threeclass_shadow import ThreeClassEval, chunk_out_src, rng

T0 = time.time()
SEEDS = (10, 11, 12, 13, 14)
HERE = os.path.dirname(os.path.abspath(__file__))

CONDS = (
    ('E1現行 s9>0.75 seg>0.75', 'cur'),
    ('seg>0.6（s9>0.75）', 'seg06'),
    ('ハイブリッド margin>=2000', 'hybrid'),
    ('組合せ margin>=2000+seg>0.6', 'combo'),
)


def log(*a):
    print(f'[{time.time() - T0:7.1f}s]', *a, flush=True)


def md5_of(fname):
    with open(os.path.join(HERE, fname), 'rb') as f:
        return hashlib.md5(f.read()).hexdigest()


def enrich(m):
    """全部かな主分類件数を足す（allkanaはexactかなも数えうるため）。"""
    m = dict(m)
    m['allkana_main'] = sum(1 for r in m['rows'] if r['main'] == '全部かな')
    return m


def fmt(label, ms, ref=None, pair_total=None):
    s = (f'{label}: exact{rng([m["exact"] for m in ms])} '
         f'許容{rng([m["tol"] for m in ms])} '
         f'安い{rng([m["cheap"] for m in ms])} '
         f'高い{rng([m["high"] for m in ms])} '
         f'安い+高い{rng([m["err"] for m in ms])} '
         f'全部かな{rng([m["allkana_main"] for m in ms])} '
         f'直し{rng([m["fix"] for m in ms])}/壊し{rng([m["brk"] for m in ms])} '
         f'重み付き{rng([m["weighted"] for m in ms])} '
         f'変更{rng([m["changed"] for m in ms])}')
    if pair_total:
        s += (f' 対両側exact{rng([m["both_exact"] for m in ms])}/{pair_total}'
              f' exact+許容{rng([m["both_tol"] for m in ms])}/{pair_total}')
    print(s)
    if ref is not None:
        diffs = []
        for seed, m, r in zip(SEEDS, ms, ref):
            diffs.append(
                f's{seed}:exact{m["exact"] - r["exact"]:+d}/'
                f'安い{m["cheap"] - r["cheap"]:+d}/'
                f'高い{m["high"] - r["high"]:+d}/'
                f'安高{m["err"] - r["err"]:+d}/'
                f'全部かな{m["allkana_main"] - r["allkana_main"]:+d}/'
                f'直し{m["fix"] - r["fix"]:+d}/'
                f'壊し{m["brk"] - r["brk"]:+d}/'
                f'重み{m["weighted"] - r["weighted"]:+d}')
        print('  └ E1現行との差（seed対応）: ' + '  '.join(diffs))


def add_ms(a, b):
    keys = ('exact', 'tol', 'cheap', 'high', 'err', 'allkana_main',
            'fix', 'brk', 'weighted', 'changed')
    return {k: a[k] + b[k] for k in keys}


def main():
    print('E1採用条件 独立seed追試 seeds=10-14 5-fold CV '
          '報告用80対不使用 原文出力なし')
    print('定義（実行時点）: 高い=absent/区切り操作1以上/下段順位25以上'
          '/手数9以上（区切り1回2手、順位罰は表示6件基準）; '
          '安い=それ以外の誤り（手数5-8の中くらい含む、区切り含むものは高い）; '
          '許容=表記ゆれ+部分かな機能語側（内容語かな化は安い/高い側）; '
          '全部かな=別枚で安い+高いに含めない; 重み付き=直し-2*壊し')
    print(f'定義ファイルmd5: chip_cost_shadow.py={md5_of("chip_cost_shadow.py")} '
          f'three_class_shadow.py={md5_of("three_class_shadow.py")}')

    data = {name: e1.load_dataset(name) for name in ('big', 'mp')}
    log('データ読み込み完了',
        {name: len(items) for name, items in data.items()})
    for name in ('big', 'mp'):
        n_sw = sum(1 for it in data[name].values()
                   if it['s9']['margin'] >= 2000)
        print(f'  {name} margin>=2000: {n_sw}件 / 全{len(data[name])}件')

    _s9_paths, s9_atoms = e1.build_s9(data, 'sentence')
    seg_atoms = e1.build_seg_atoms(data)
    atoms = s9_atoms + seg_atoms
    abi = e1.atoms_by_item(atoms)
    probs = {seed: e1.cv_probs(atoms, seed) for seed in SEEDS}
    log('候補構築・判別器CV完了', f's9原子{len(s9_atoms)} seg原子{len(seg_atoms)}')

    ev = ThreeClassEval(data)
    log('三分類器読み込み完了')

    # 古典（新定義での物差し確認用）
    for name in ('big', 'mp'):
        outs = {i: it['base'] for i, it in data[name].items()}
        fmt(f'古典1位 {name}', [enrich(ev.evaluate(name, outs))],
            pair_total=126 if name == 'mp' else None)

    # 条件別出力（seed別・dataset別）
    outs_by = {}  # (cond, seed, name) -> outs
    for seed in SEEDS:
        for name in ('big', 'mp'):
            cur, seg06 = {}, {}
            for i, it in data[name].items():
                cur[i], _ = chunk_out_src(
                    it, abi.get((name, i), []), probs[seed],
                    {'s9': 0.75, 'seg': 0.75})
                seg06[i], _ = chunk_out_src(
                    it, abi.get((name, i), []), probs[seed],
                    {'s9': 0.75, 'seg': 0.6})
            outs_by[('cur', seed, name)] = cur
            outs_by[('seg06', seed, name)] = seg06
            outs_by[('hybrid', seed, name)] = {
                i: (it['s9']['out'] if it['s9']['margin'] >= 2000
                    else cur[i])
                for i, it in data[name].items()}
            outs_by[('combo', seed, name)] = {
                i: (it['s9']['out'] if it['s9']['margin'] >= 2000
                    else seg06[i])
                for i, it in data[name].items()}
    log('条件別出力構築完了')

    ms_by = {}  # (cond, name) -> seed別metrics
    for _label, cond in CONDS:
        for name in ('big', 'mp'):
            ms_by[(cond, name)] = [
                enrich(ev.evaluate(name, outs_by[(cond, seed, name)]))
                for seed in SEEDS]
    log('三分類評価完了')

    print('== 1. 独立seed10-14 条件比較（big/mp別）')
    for label, cond in CONDS:
        for name in ('big', 'mp'):
            fmt(f'{label} {name}', ms_by[(cond, name)],
                ref=None if cond == 'cur' else ms_by[('cur', name)],
                pair_total=126 if name == 'mp' else None)

    print('== 2. 文脈条件付き仮説の形: big現行 + mpだけ変更（big+mp合算）')
    print('  注意: big/mpは文脈の有無以外（データの性質・件数・文の作り）'
          'でも違うため交絡する。合算の改善を「文脈があるときだけ効く」'
          '証拠とは読めない。')
    total_cur = [add_ms(ms_by[('cur', 'big')][k], ms_by[('cur', 'mp')][k])
                 for k in range(len(SEEDS))]
    fmt('合算 全現行（big現行+mp現行）', total_cur)
    for label, cond in (('mpだけseg>0.6', 'seg06'),
                        ('mpだけハイブリッド', 'hybrid'),
                        ('mpだけ組合せ', 'combo')):
        total = [add_ms(ms_by[('cur', 'big')][k], ms_by[(cond, 'mp')][k])
                 for k in range(len(SEEDS))]
        fmt(f'合算 big現行+{label}', total, ref=total_cur)
    for label, cond in (('全seg>0.6', 'seg06'), ('全組合せ', 'combo')):
        total = [add_ms(ms_by[(cond, 'big')][k], ms_by[(cond, 'mp')][k])
                 for k in range(len(SEEDS))]
        fmt(f'合算 {label}（参考）', total, ref=total_cur)
    log('完了')


if __name__ == '__main__':
    main()
