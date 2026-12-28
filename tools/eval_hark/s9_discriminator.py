#!/usr/bin/env python3
"""S9検証・修正の判別器オフライン学習（2026-12-27、方向転換後の本線）。

古典最終とS9が食い違うchunkについて、素性から
自動採用 / 印 / 古典維持 の三択を決める小さな判別器（ロジスティック回帰）を
big＋最小対調整用で学習し、文単位（最小対は対単位）の交差検証で評価する。
報告用候補80対は使わない。既定挙動は変えない（影評価のみ）。

ラベル: そのchunkだけを適用した文が lenient で
  誤→正 = fix(1) / 正→誤 = break(0) / それ以外 = neutral（学習から除外し別集計）
素性: S9区間マージン(log)、古典区間マージン（marginVsRival）、区間候補の
  bestScore差・bestPoolRank、読み長代理（chunk長）、表記種別（漢字/かな/カタカナ/数字）、
  文脈有無（big=なし、最小対=左+画面）、位置、exprFeature。
保護: 学習・辞書・確定由来の区間（sourcesに user_dictionary / learned_dictionary を
  含む古典側表記）は自動採用対象から外す。big/最小対の記録では該当が無いため
  実データでは発火しないが、判定経路としては組み込む。
"""
import sys, os, re, difflib, collections, math
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from s9_verify import (load_big, load_mp, load_pool, load_s9, span_margins,
                       metrics, fix_break, TOOLS)
from ev2 import lenient_eq, nfkc

KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')
KATA = re.compile(r'[ァ-ヺー]')
HIRA = re.compile(r'[ぁ-ゖ]')
DIGIT = re.compile(r'[0-9０-９]')


def load_segment_records(path):
    d = collections.defaultdict(dict)
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 12:
            continue
        rec = dict(start=int(f[1]), end=int(f[2]), reading=f[3], surface=f[4],
                   sources=set(f[5].split('+')), rank=int(f[6]),
                   score=float(f[7]), cost=int(f[8]), type=int(f[9]),
                   expr=float(f[10]),
                   margin=float(f[11]) if f[11] else None)
        key = nfkc(f[4])
        if key not in d[f[0]] or rec['score'] > d[f[0]][key]['score']:
            d[f[0]][key] = rec
    return d


def surface_kind(s):
    return [1.0 if KANJI.search(s) else 0.0,
            1.0 if KATA.search(s) else 0.0,
            1.0 if HIRA.search(s) else 0.0,
            1.0 if DIGIT.search(s) else 0.0]


UI_WORDS = ('送信', '戻る', '設定', '検索', 'ホーム', 'メニュー', 'キャンセル',
            '保存', '削除', '編集', '共有', '通知', 'プロフィール', 'フォロー',
            'いいね', 'コメント', '投稿', 'ログイン', '次へ', '完了', '閉じる')


def screen_quality_feats(screen, c_chunk, s_chunk, classical='', i1=0, i2=0):
    """画面品質素性（敵対的画面 adv/unr の切り分け、2026-12-27）。

    画面が「相手の発話らしい文」か「UI文言・ラベルらしい短文」か、
    S9側だけが画面にある敵対型か、を判別器へ渡す。相手/自分は
    オフライン記録に無いため、構造化画面（StructuredScreenContext.quality）
    の代理として文らしさ・UIらしさ・長さで近似する。
    Kotlin側 S9Discriminator.screenQualityFeats と同一定義。
    """
    if not screen:
        return [0.0] * 9
    s_in = bool(s_chunk) and s_chunk in screen
    c_in = bool(c_chunk) and c_chunk in screen
    kana = len(HIRA.findall(screen)) + len(KATA.findall(screen))
    sentence_like = kana / max(len(screen), 1)
    if any(p in screen for p in '。！？!?、'):
        sentence_like = min(1.0, sentence_like + 0.3)
    ui_like = 1.0 if (any(w in screen for w in UI_WORDS)
                      or (len(screen) <= 8 and kana == 0)) else 0.0
    # 画面と両候補の共有漢字・カタカナ（話題の近さの代理。敵対画面では
    # 競合語だけが共有され、無関係画面ではほぼ共有されない）
    def content_chars(x):
        return {ch for ch in x if KANJI.match(ch) or KATA.match(ch)}
    shared = content_chars(screen) & (content_chars(c_chunk) | content_chars(s_chunk))
    overlap = len(shared) / max(len(content_chars(c_chunk) | content_chars(s_chunk)), 1)
    # 敵対画面の切り分け: 画面が競合語だけを含み、文の残り（chunk外）と
    # 話題を共有しない型（adv）と、画面が文全体の手がかりになる型（rel）を分ける。
    rest = classical[:i1] + classical[i2:] if classical else ''
    rest_chars = content_chars(rest)
    rest_overlap = (len(content_chars(screen) & rest_chars)
                    / max(len(rest_chars), 1)) if rest_chars else 0.0
    # S9表記が画面でより長い漢字語の一部（講演会の講演等）なら、
    # その語自体を打っている証拠としては弱い。
    embedded = 0.0
    if s_in:
        j = screen.find(s_chunk)
        before = screen[j - 1] if j > 0 else ''
        after = screen[j + len(s_chunk)] if j + len(s_chunk) < len(screen) else ''
        if (before and KANJI.match(before)) or (after and KANJI.match(after)):
            embedded = 1.0
    return [1.0 if s_in and not c_in else 0.0,
            1.0 if s_in and c_in else 0.0,
            math.log1p(len(screen)) / 4.0,
            sentence_like, ui_like, overlap, rest_overlap, embedded,
            # 敵対型の交互作用: S9側だけが短いラベル様画面の長い語の一部にある
            (1.0 if s_in and not c_in else 0.0) * (1.0 - sentence_like) * embedded]


def extract(rows, pool, segrec, s9, has_context, dataset,
            lat_surfaces=None, lat_feat_fn=None):
    """食い違うchunkの一覧。各要素は素性・ラベル・適用情報を持つ。

    lat_surfaces（id -> 表記集合、NFKC済み）を渡すと、S9側表記の候補条件を
    区間候補・画面表現から全ラティス表記まで緩める。lat_feat_fn を渡すと
    lat_feat_fn(id, c_chunk, s_chunk, s_rec, c_rec, chunk_margin, has_context,
    in_screen) の戻り値を素性末尾へ追加する（影評価用、既定は従来通り）。
    """
    items = []
    for i, r in rows.items():
        classical = pool[i]['final']
        s = s9[i]
        if nfkc(classical) == nfkc(s['out']):
            continue
        sm = difflib.SequenceMatcher(None, classical, s['out'], autojunk=False)
        margins = span_margins(s)
        base_ok = any(lenient_eq(classical, x) for x in r['exp'])
        for op, i1, i2, j1, j2 in sm.get_opcodes():
            if op == 'equal':
                continue
            c_chunk, s_chunk = classical[i1:i2], s['out'][j1:j2]
            if c_chunk and s_chunk and lenient_eq(c_chunk, s_chunk):
                continue  # 表記ゆれ・かな化だけの差分は表記レイヤーの仕事
            s_rec = segrec.get(i, {}).get(nfkc(s_chunk)) if s_chunk else None
            in_screen = bool(s_chunk) and s_chunk in (r.get('screen') or '')
            s_in_lat = bool(s_chunk) and lat_surfaces is not None \
                and nfkc(s_chunk) in lat_surfaces.get(i, ())
            if s_chunk and s_rec is None and not in_screen and not s_in_lat:
                continue  # 読み対応の代理: 区間候補か画面表現（緩和時はラティス表記）にある表記だけ
            c_rec = segrec.get(i, {}).get(nfkc(c_chunk)) if c_chunk else None
            protected = bool(c_rec and c_rec['sources'] &
                             {'user_dictionary', 'learned_dictionary'})
            chunk_margin = min(margins[j1:j2]) if j2 > j1 and margins else s['margin']
            chunk_margin = min(chunk_margin, 1e6)
            applied = classical[:i1] + s_chunk + classical[i2:]
            applied_ok = any(lenient_eq(applied, x) for x in r['exp'])
            label = 1 if (applied_ok and not base_ok) else \
                0 if (base_ok and not applied_ok) else -1
            hc = has_context(i, r) if callable(has_context) else has_context
            feats = [
                math.log1p(max(chunk_margin, 0.0)),
                1.0 if chunk_margin >= 500 else 0.0,
                1.0 if chunk_margin >= 2000 else 0.0,
                (c_rec['margin'] if c_rec and c_rec['margin'] is not None else 0.0),
                1.0 if c_rec and c_rec['margin'] is not None else 0.0,
                ((s_rec['score'] - c_rec['score'])
                 if s_rec and c_rec else 0.0),
                (s_rec['rank'] / 50.0 if s_rec else 1.0),
                (c_rec['rank'] / 50.0 if c_rec else 1.0),
                len(s_chunk), len(c_chunk), len(s_chunk) - len(c_chunk),
                (s_rec['expr'] if s_rec else 0.0),
                1.0 if in_screen else 0.0,
                1.0 if hc else 0.0,
                i1 / max(len(classical), 1),
                len(r['reading']) / 32.0,
            ] + surface_kind(s_chunk) + surface_kind(c_chunk) + [
                # 古典表記そのものが画面にある = 表現バンクが古典側を支持。
                # 人名表記（髙橋等）をS9が一般表記へ壊す型を止める（extra-namesで
                # 該当3件すべてbreak、fix0。2026-12-27 教師拡充で発見）。
                1.0 if c_chunk and c_chunk in (r.get('screen') or '') else 0.0,
            ] + screen_quality_feats(r.get('screen') or '', c_chunk, s_chunk, classical, i1, i2)
            if lat_feat_fn is not None:
                feats += lat_feat_fn(i, c_chunk, s_chunk, s_rec, c_rec,
                                     chunk_margin, hc, in_screen)
            items.append(dict(id=i, dataset=dataset, feats=feats, label=label,
                              s_seg_known=s_rec is not None, s_in_lat=s_in_lat,
                              in_screen=in_screen,
                              protected=protected, i1=i1, i2=i2,
                              c_chunk=c_chunk, s_chunk=s_chunk,
                              reading=r['reading'], exp=r['exp'],
                              classical=classical,
                              group=r.get('pair', i), split=r.get('split', ''),
                              screen=r.get('screen') or ''))
    return items


FEAT_NAMES = ['log_s9margin', 'margin>=500', 'margin>=2000', 'classical_margin',
              'classical_margin_known', 'score_diff', 's9_rank', 'classical_rank',
              'len_s', 'len_c', 'len_diff', 'expr', 'in_screen', 'has_context',
              'pos_ratio', 'reading_len',
              's_kanji', 's_kata', 's_hira', 's_digit',
              'c_kanji', 'c_kata', 'c_hira', 'c_digit', 'classical_in_screen',
              's_in_screen_only', 'both_in_screen', 'screen_len_log',
              'screen_sentence_like', 'screen_ui_like', 'screen_overlap',
              'screen_rest_overlap', 's_in_screen_embedded', 'screen_adv_risk']


def train_logreg(X, y, l2=1.0, iters=300, lr=0.5):
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    # 壊し2倍: break(0) の重みを2倍にする
    sw = np.where(y == 1, 1.0, 2.0)
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def predict(model, X):
    w, b, mu, sd = model
    return 1 / (1 + np.exp(-(((X - mu) / sd) @ w + b)))


def load_extra():
    """既存セット（screen/in/reg/dia/names/hira/hai）の教師拡充用ローダ。

    入力は eval-out11/extra.tsv（idは dataset:元id）、古典は extra_base.*、
    S9は extra_s9.out.tsv（文脈=画面文があれば画面文、無ければ左文脈）。
    グループは読み（同じ読みの画面違いで漏らさない）。報告用候補80対は含まない。
    """
    base = f'{TOOLS}/eval-out11'
    rows = {}
    for line in open(f'{base}/extra.tsv', encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        rows[c[0]] = dict(ctx=c[2], reading=c[3], exp=c[4].split('|'),
                          screen=c[5] if len(c) > 5 else '', pair=c[3], split=c[1])
    meta = {}
    for line in open(f'{base}/extra_meta.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        meta[f[0]] = dict(dataset=f[1], split=f[2], has_context=f[3] == '1')
    return rows, meta, load_pool(f'{base}/extra_base.pool.tsv'), \
        load_segment_records(f'{base}/extra_base.segments.tsv'), \
        load_s9(f'{base}/extra_s9.out.tsv')


def main():
    # 入力prefixは環境変数で差し替え可能（enum上限・プール取り込み条件の再試行用）。
    # 既定は従来の eval-out6 base。報告用候補80対は使わない。
    big_prefix = os.environ.get('NK_DISC_BIG_PREFIX', f'{TOOLS}/eval-out6/big_base')
    mp_prefix = os.environ.get('NK_DISC_MP_PREFIX', f'{TOOLS}/eval-out6/mp_tune_base')
    print(f'big_prefix={big_prefix} mp_prefix={mp_prefix}')
    big_rows, mp_rows = load_big(), load_mp()
    big_pool = load_pool(f'{big_prefix}.pool.tsv')
    mp_pool = load_pool(f'{mp_prefix}.pool.tsv')
    items = extract(big_rows, big_pool,
                    load_segment_records(f'{big_prefix}.segments.tsv'),
                    load_s9(f'{TOOLS}/eval-out9/big_s9.out.tsv'), False, 'big')
    items += extract(mp_rows, mp_pool,
                     load_segment_records(f'{mp_prefix}.segments.tsv'),
                     load_s9(f'{TOOLS}/eval-out8/s9_ctx.out.tsv'), True, 'mp')
    datasets = [('big', big_rows, big_pool), ('mp', mp_rows, mp_pool)]
    if '--extra' in sys.argv:
        # 教師拡充: 既存セットを追加。hira（表記同調）は notation と同じく
        # 表記レイヤーの仕事なので学習から外し、別集計だけする。
        ex_rows, ex_meta, ex_pool, ex_seg, ex_s9 = load_extra()
        for ds in sorted({m['dataset'] for m in ex_meta.values()}):
            sub_rows = {i: r for i, r in ex_rows.items()
                        if ex_meta[i]['dataset'] == ds}
            sub_items = extract(
                sub_rows, ex_pool, ex_seg, ex_s9,
                lambda i, r: ex_meta[i]['has_context'], f'extra-{ds}')
            if ds == 'hira':
                hl = [it for it in sub_items if it['label'] >= 0]
                print(f'  extra-hira（学習除外）: chunk={len(sub_items)} '
                      f'fix={sum(it["label"] for it in hl)} '
                      f'break={sum(1-it["label"] for it in hl)}')
                continue
            items += sub_items
            datasets.append((f'extra-{ds}', sub_rows, ex_pool))
    lab = [it for it in items if it['label'] >= 0 and not it['protected']]
    print(f'chunk総数={len(items)} ラベル付き={len(lab)} '
          f'fix={sum(it["label"] for it in lab)} break={sum(1-it["label"] for it in lab)} '
          f'neutral={sum(1 for it in items if it["label"] < 0)} '
          f'保護={sum(1 for it in items if it["protected"])}')
    for ds in sorted({it['dataset'] for it in lab}):
        sub = [it for it in lab if it['dataset'] == ds]
        print(f'  {ds}: fix={sum(it["label"] for it in sub)} '
              f'break={sum(1-it["label"] for it in sub)}')

    X = np.array([it['feats'] for it in lab], dtype=float)
    y = np.array([it['label'] for it in lab], dtype=float)
    groups = [f"{it['dataset']}:{it['group']}" for it in lab]
    uniq = sorted(set(groups))
    rng = np.random.RandomState(0)
    rng.shuffle(uniq)
    fold_of = {g: k % 5 for k, g in enumerate(uniq)}
    oof = np.zeros(len(lab))
    for k in range(5):
        tr = np.array([fold_of[g] != k for g in groups])
        te = ~tr
        oof[te] = predict(train_logreg(X[tr], y[tr]), X[te])
    for it, p in zip(lab, oof):
        it['prob'] = float(p)

    print('\ncoverage-precision（交差検証、自動採用=prob>=th）')
    print('th    採用  fix break 精度    重み付き(fix-2break) 印帯(0.3<=p<th)')
    for th in (0.5, 0.6, 0.7, 0.8, 0.9):
        sel = [it for it in lab if it['prob'] >= th]
        fix = sum(it['label'] for it in sel)
        brk = len(sel) - fix
        mark = sum(1 for it in lab if 0.3 <= it['prob'] < th)
        print(f'{th:.1f}  {len(sel):4d}  {fix:3d} {brk:4d}  '
              f'{fix/max(len(sel),1):.3f}   {fix-2*brk:+4d}                {mark}')

    # 文単位の適用評価（OOF確率で自動採用chunkだけ適用）
    prob_by_chunk = {(it['dataset'], it['id'], it['i1'], it['i2']): it['prob']
                     for it in lab}
    for label, rows, pool in datasets:
        base = {i: pool[i]['final'] for i in rows}
        print(f'\n{label} 古典 exact/誤/全部かな化/高い={metrics(rows, base, pool)}')
        for th in (0.5, 0.7, 0.9):
            outs = dict(base)
            # 同一文の複数chunkは右から適用して位置ずれを避ける
            sel = [it for it in lab if it['dataset'] == label and it['prob'] >= th]
            for it in sorted(sel, key=lambda z: -z['i1']):
                cur = outs[it['id']]
                if cur[it['i1']:it['i2']] == it['c_chunk']:
                    outs[it['id']] = cur[:it['i1']] + it['s_chunk'] + cur[it['i2']:]
            fix, brk, cases = fix_break(rows, base, outs)
            extra = ''
            if label == 'mp':
                pairs = collections.defaultdict(list)
                for i, r in rows.items():
                    pairs[r['pair']].append(
                        nfkc(outs[i]) in {nfkc(x) for x in r['exp']})
                extra = f" 対両側={sum(1 for v in pairs.values() if all(v))}/126"
            print(f'  自動採用 th={th}: exact/誤/全部かな化/高い={metrics(rows, outs, pool)} '
                  f'直し/壊し={fix}/{brk} 重み付き={fix-2*brk}{extra}')

    # 敵対的画面の切り分け（adv=画面に競合語 / unr=無関係画面、th=0.5 OOF）
    print('\n画面種別内訳（extra、th=0.5自動採用）')
    for ds in sorted({it['dataset'] for it in lab if it['dataset'].startswith('extra-')}):
        for sp in sorted({it.get('split', '') for it in lab if it['dataset'] == ds}):
            sub = [it for it in lab if it['dataset'] == ds and it.get('split', '') == sp]
            sel = [it for it in sub if it['prob'] >= 0.5]
            fix = sum(it['label'] for it in sel); brk = len(sel) - fix
            print(f"  {ds}/{sp}: ラベル{len(sub)} (fix{sum(it['label'] for it in sub)}"
                  f"/break{len(sub)-sum(it['label'] for it in sub)}) "
                  f"採用{len(sel)} fix{fix}/break{brk} 重み付き{fix-2*brk:+d}")

    if '--extra' in sys.argv:
        # 汎化確認: big+mpだけで学習して extra を予測（教師拡充前の判別器が
        # 既存セットでも壊さないか）と、その逆（extraだけで学習して big+mp）。
        for train_ds, test_name in ((('big', 'mp'), 'extra'), (None, 'big+mp')):
            if train_ds:
                tr = np.array([it['dataset'] in train_ds for it in lab])
            else:
                tr = np.array([it['dataset'].startswith('extra-') for it in lab])
            te = ~tr
            probs = predict(train_logreg(X[tr], y[tr]), X[te])
            yte = y[te]
            for th in (0.5, 0.7):
                sel = probs >= th
                fix = int(yte[sel].sum()); brk = int(sel.sum()) - fix
                print(f'汎化 {test_name} th={th}: 採用={int(sel.sum())} fix={fix} '
                      f'break={brk} 重み付き={fix-2*brk}')

    model = train_logreg(X, y)
    w, b, mu, sd = model
    print('\n全データ学習の係数（標準化後、大きい順）')
    for name, coef in sorted(zip(FEAT_NAMES, w), key=lambda z: -abs(z[1])):
        print(f'  {name}: {coef:+.3f}')
    if '--export-json' in sys.argv:
        import json
        path = sys.argv[sys.argv.index('--export-json') + 1]
        with open(path, 'w', encoding='utf-8') as fh:
            json.dump(dict(features=FEAT_NAMES, weights=w.tolist(), bias=float(b),
                           mean=mu.tolist(), sd=sd.tolist()), fh)
        print(f'exported -> {path}')
    if '--cases-out' in sys.argv:
        # 2次チェック用: th=0.5自動採用の文単位変更事例（OOF）
        path = sys.argv[sys.argv.index('--cases-out') + 1]
        with open(path, 'w', encoding='utf-8') as fh:
            for label, rows, pool in datasets:
                base = {i: pool[i]['final'] for i in rows}
                outs = dict(base)
                sel = [it for it in lab if it['dataset'] == label and it['prob'] >= 0.5]
                for it in sorted(sel, key=lambda z: -z['i1']):
                    cur = outs[it['id']]
                    if cur[it['i1']:it['i2']] == it['c_chunk']:
                        outs[it['id']] = cur[:it['i1']] + it['s_chunk'] + cur[it['i2']:]
                _, _, cases = fix_break(rows, base, outs)
                for kind, i, r, bb, oo in cases:
                    fh.write(f"{label}\t{kind}\t{i}\t{r['reading']}\t{'|'.join(r['exp'])}\t{bb}\t{oo}\n")
        print(f'cases -> {path}')


if __name__ == '__main__':
    main()
