#!/usr/bin/env python3
"""AiTop.spanMargins 充填（7de7c47）後の影素性分布ずれ＋判別器再学習チェック。

既定挙動は変えない（オフライン影評価のみ、報告用80対は使わない、個人ログなし、
再推論なし: S9出力キャッシュの区間margin列をそのまま使う）。

背景: 実機 S9Discriminator.shadowEvaluate は従来 ai.spanMargins が null のため
素性 s9SpanMargin（log1p・>=500・>=2000 の3素性）へ文全体 margin を渡していた。
オフライン学習（s9_discriminator.extract）は区間 margin 前提なので、埋め込み重み
に対して入力分布がずれていた。7de7c47 で nativeMark が区間 margin を充填し、
shadowEvaluate は印区間内の語の区間 margin の最小値を渡すようになった。
本スクリプトはその「旧=文全体 margin / 新=区間 margin」の差を定量化する。

測定:
1. 分布: 旧・新の生margin（1e6クリップ）と log1p 素性の mean/sd/分位点、
   >=500 / >=2000 率、相関（Pearson/Spearman）、span>whole 率を
   データセット×ラベル（直し/壊し/中立）別に出す。
   母集団は2つ: (A) 判別器チャンク（s9_discriminator.extract、区間記録か
   画面にある表記のみ） (B) 印近似母集団（区間記録条件なし・文全体>=500
   ゲートあり。実機 AiMarks は読み共通切れ目切りなので表面diffは近似）。
2. 凍結重み: 実機埋め込み重み（S9Discriminator.kt から直接読む）を旧・新
   素性へ当て、p分布・p>0.75/0.5 採用内訳・閾値跨ぎ・文単位指標の差を出す。
   重みは新素性でこの母集団を学習したものなので新側は in-sample。
   「実機の影確率がどれだけ動くか」の直接測定であり汎化の証拠ではない。
3. 再学習CV: 旧素性・新素性それぞれで判別器を再学習し 5-fold×3seed
   （fold は chunk_diff_shadow.fold_of、big=文・mp=対単位、big+mp合算学習、
   壊し2倍＋同一文同ラベル 1/sqrt(n) 重み＝distill_e0e2 cv_probs と同条件、
   全部かなガード付きチャンク採用）で p>0.75（主）/0.5 の文単位指標
   exact/高い/全部かな/直し/壊し/重み付き（壊し2倍）を比べる。

データ: big=eval-out14/pool200_big、mp は2条件。
  - embedded条件: mp=eval-out14/combined_mp（埋め込み重みの学習データ。
    素性mean/sdが Kotlin の MEAN/SD と一致することで同定した）
  - distill条件: mp=eval-out14/mp_base（lattice_teacher_shadow.SETS、
    distill_e0e2_shadow と同じ。bigは両条件で同一）
S9出力: big=eval-out9/big_s9.out.tsv（左文脈なし）/ mp=eval-out8/s9_ctx.out.tsv
（左+画面）。区間marginは s9_batch が s9_mark_spans（k=64、実機 PATHS_K=64と
同じ）で出した語ごとの値（整数切り捨て。実機ヘッダは小数3桁）。
旧素性は実機 features() 通り [0,1e6] クリップする。distill_e0e2 の device
条件は文全体 margin を上クリップしておらず、margin=1e9（2位経路なし）の
チャンクで log 素性が 20.7 まで伸びていた点に注意（本スクリプトで件数を出す）。
"""
import collections
import difflib
import math
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from chunk_diff_shadow import fold_of, sentence_metrics
from ev2 import lenient_eq, nfkc
from lattice_teacher_shadow import SETS, load_rows
from s9_discriminator import FEAT_NAMES, extract, load_segment_records, predict
from s9_verify import load_pool, load_s9, span_margins

TOOLS = os.path.expanduser('~/workspace/tools')
REPO = os.path.expanduser('~/workspace/projects/necookey-hark')
CAP = 1e6
LABELS = ((1, '直し'), (0, '壊し'), (-1, '中立'))


# ---------- 素性・学習（distill_e0e2 cv_probs / constrained train_weighted_logreg と同条件） ----------
def margin_feats(margin):
    """実機 S9Discriminator.features の先頭3素性（[0,1e6]クリップ）。"""
    m = min(max(margin, 0.0), CAP)
    return [math.log1p(m), 1.0 if m >= 500 else 0.0,
            1.0 if m >= 2000 else 0.0]


def train_weighted_logreg(X, y, extra_w, l2=1.0, iters=300, lr=0.5):
    mu, sd = X.mean(0), X.std(0) + 1e-9
    Xs = (X - mu) / sd
    w = np.zeros(X.shape[1])
    b = 0.0
    sw = np.where(y == 1, 1.0, 2.0) * extra_w  # 壊し2倍
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Xs @ w + b)))
        g = (p - y) * sw
        w -= lr * (Xs.T @ g / sw.sum() + l2 * w / len(y))
        b -= lr * g.sum() / sw.sum()
    return w, b, mu, sd


def cv_probs(chunks, seed, feat_key):
    probs = {}
    for fold in range(5):
        train, test = [], []
        for c in chunks:
            if fold_of(c['dataset'], c['group'], seed) == fold:
                test.append(c)
            elif c['label'] >= 0 and not c['protected']:
                train.append(c)
        counts = collections.Counter(
            (c['dataset'], c['id'], c['label']) for c in train)
        extra_w = np.array([1.0 / math.sqrt(counts[(c['dataset'], c['id'],
                                                    c['label'])])
                            for c in train])
        X = np.array([c[feat_key] for c in train], dtype=float)
        y = np.array([c['label'] for c in train], dtype=float)
        model = train_weighted_logreg(X, y, extra_w)
        Xt = np.array([c[feat_key] for c in test], dtype=float)
        for c, p in zip(test, predict(model, Xt)):
            probs[id(c)] = float(p)
    return probs


# ---------- データ ----------
def load_config(mp_prefix):
    """判別器チャンク（旧/新素性付き）と文単位評価用 items を返す。"""
    prefixes = {'big': f'{TOOLS}/eval-out14/pool200_big', 'mp': mp_prefix}
    chunks, data, s9_all = [], {}, {}
    for name in ('big', 'mp'):
        rows = load_rows(name)
        pool = load_pool(f'{prefixes[name]}.pool.tsv')
        segrec = load_segment_records(f'{prefixes[name]}.segments.tsv')
        s9 = load_s9(SETS[name]['s9'])
        s9_all[name] = s9
        items = extract(rows, pool, segrec, s9, name == 'mp', name)
        for c in items:
            whole = s9[c['id']]['margin']
            c['whole'] = whole
            # extract の素性0は log1p(min(max(chunk_margin,0),1e6)) なので
            # クリップ済み区間marginは expm1 で戻せる（1e9番兵は1e6に潰れる。
            # キャッシュは整数切り捨てなので丸めて浮動小数誤差を除く）
            c['span'] = float(round(math.expm1(c['feats'][0])))
            c['feats_new'] = list(c['feats'])
            c['feats_old'] = margin_feats(whole) + list(c['feats'][3:])
            # distill_e0e2 の device 条件（上クリップなし）の再現用
            c['feats_old_distill'] = [math.log1p(max(whole, 0.0)),
                                      1.0 if whole >= 500 else 0.0,
                                      1.0 if whole >= 2000 else 0.0] \
                + list(c['feats'][3:])
        chunks += items
        data[name] = {i: dict(row=r, base=pool[i]['final'], pool=pool[i])
                      for i, r in rows.items()}
    return chunks, data, s9_all


def mark_like_chunks(data, s9_all):
    """印近似母集団: 区間記録条件なし・文全体margin>=500・表記ゆれ除外。"""
    out = []
    for name in ('big', 'mp'):
        for i, it in data[name].items():
            classical, s = it['base'], s9_all[name][i]
            if s['margin'] < 500 or nfkc(classical) == nfkc(s['out']):
                continue
            margins = span_margins(s)
            base_ok = any(lenient_eq(classical, x) for x in it['row']['exp'])
            sm = difflib.SequenceMatcher(None, classical, s['out'],
                                         autojunk=False)
            for op, i1, i2, j1, j2 in sm.get_opcodes():
                if op == 'equal':
                    continue
                c_chunk, s_chunk = classical[i1:i2], s['out'][j1:j2]
                if c_chunk and s_chunk and lenient_eq(c_chunk, s_chunk):
                    continue
                fallback = not (j2 > j1 and margins)
                span = s['margin'] if fallback else min(margins[j1:j2])
                applied = classical[:i1] + s_chunk + classical[i2:]
                applied_ok = any(lenient_eq(applied, x)
                                 for x in it['row']['exp'])
                label = 1 if (applied_ok and not base_ok) else \
                    0 if (base_ok and not applied_ok) else -1
                out.append(dict(dataset=name, id=i, label=label,
                                whole=s['margin'],
                                span=min(max(span, 0.0), CAP),
                                fallback=fallback, protected=False))
    return out


# ---------- 分布統計 ----------
def spearman(a, b):
    def ranks(x):
        order = np.argsort(x, kind='stable')
        r = np.empty(len(x), dtype=float)
        r[order] = np.arange(len(x), dtype=float)
        # 同順位は平均順位
        sx = np.asarray(x)[order]
        i = 0
        while i < len(x):
            j = i
            while j + 1 < len(x) and sx[j + 1] == sx[i]:
                j += 1
            if j > i:
                r[order[i:j + 1]] = r[order[i:j + 1]].mean()
            i = j + 1
        return r
    ra, rb = ranks(a), ranks(b)
    if ra.std() == 0 or rb.std() == 0:
        return float('nan')
    return float(np.corrcoef(ra, rb)[0, 1])


def dist_line(tag, sub):
    if not sub:
        print(f'  {tag}: n=0')
        return
    whole = np.array([min(max(c['whole'], 0.0), CAP) for c in sub])
    span = np.array([c['span'] for c in sub])
    lo, ln = np.log1p(whole), np.log1p(span)
    q = lambda x: '/'.join(f'{v:.0f}' for v in
                           np.percentile(x, [10, 25, 50, 75, 90]))
    corr = float(np.corrcoef(lo, ln)[0, 1]) if lo.std() and ln.std() \
        else float('nan')
    print(f'  {tag}: n={len(sub)}')
    print(f'    旧whole 生mean{whole.mean():.0f} 分位10/25/50/75/90={q(whole)} '
          f'log mean{lo.mean():.2f} sd{lo.std():.2f} '
          f'>=500 {100 * (whole >= 500).mean():.1f}% '
          f'>=2000 {100 * (whole >= 2000).mean():.1f}% '
          f'cap1e6 {100 * (whole >= CAP).mean():.1f}%')
    print(f'    新span  生mean{span.mean():.0f} 分位10/25/50/75/90={q(span)} '
          f'log mean{ln.mean():.2f} sd{ln.std():.2f} '
          f'>=500 {100 * (span >= 500).mean():.1f}% '
          f'>=2000 {100 * (span >= 2000).mean():.1f}% '
          f'cap1e6 {100 * (span >= CAP).mean():.1f}%')
    med = float(np.median(ln - lo))
    if abs(med) < 0.005:
        med = 0.0
    print(f'    差 log平均{(ln - lo).mean():+.2f} 中央値{med:+.2f} '
          f'相関 Pearson(log){corr:.3f} Spearman{spearman(lo, ln):.3f} '
          f'span>whole+1 {100 * (span > whole + 1).mean():.1f}% '
          f'ほぼ同値 {100 * (np.abs(span - whole) <= 1).mean():.1f}% '
          f'span<whole-1 {100 * (span < whole - 1).mean():.1f}%')


def distribution(chunks, title):
    print(f'== 分布 {title}')
    for name in ('big', 'mp'):
        sub = [c for c in chunks if c['dataset'] == name]
        dist_line(f'{name} 全体', sub)
        for lab, lab_name in LABELS:
            dist_line(f'{name} {lab_name}',
                      [c for c in sub if c['label'] == lab])
    dist_line('big+mp 全体', chunks)
    for lab, lab_name in LABELS:
        dist_line(f'big+mp {lab_name}',
                  [c for c in chunks if c['label'] == lab])


# ---------- 文単位評価 ----------
KANJI = re.compile(r'[㐀-䶿一-鿿豈-﫿々]')


def chunk_outs(data, name, chunks, probs, th):
    by_item = collections.defaultdict(list)
    for c in chunks:
        if c['dataset'] == name:
            by_item[c['id']].append(c)
    outs = {}
    for i, it in data[name].items():
        base = it['base']
        taken = [c for c in by_item.get(i, [])
                 if not c['protected'] and probs.get(id(c), 0.0) > th]
        def apply(taken):
            parts, pos = [], 0
            for c in sorted(taken, key=lambda x: x['i1']):
                parts.append(base[pos:c['i1']])
                parts.append(c['s_chunk'])
                pos = c['i2']
            parts.append(base[pos:])
            return ''.join(parts)
        # 全部かなガード（distill chunk_out_item と同じ: 最低pから外す）
        while taken and KANJI.search(base) \
                and not KANJI.search(apply(taken)):
            taken.remove(min(taken, key=lambda c: probs.get(id(c), 0.0)))
        outs[i] = apply(taken) if taken else base
    return outs


def fmt_m(label, m, name):
    s = (f'  {label} {name}: exact {m["exact"]} 誤{m["err"]} '
         f'高い{m["high"]} 全部かな{m["allkana"]} '
         f'直し{m["fix"]}/壊し{m["brk"]} 重み付き{m["weighted"]} '
         f'高い救済{m["rescued"]}/新規{m["newhigh"]}')
    if name == 'mp':
        s += f' 対両側{m["both"]}/126'
    print(s)


def adoption(chunks, probs, th):
    cnt = collections.Counter()
    for c in chunks:
        if not c['protected'] and probs.get(id(c), 0.0) > th:
            cnt[c['label']] += 1
    return cnt


def rng(vals):
    return f'{min(vals)}-{max(vals)}' if min(vals) != max(vals) else str(vals[0])


# ---------- 凍結埋め込み重み ----------
def load_embedded():
    src = open(f'{REPO}/app/src/main/java/com/kazumaproject/'
               'markdownhelperkeyboard/converter/candidatebar/'
               'S9Discriminator.kt', encoding='utf-8').read()
    def arr(name):
        m = re.search(rf'private val {name} = doubleArrayOf\((.*?)\)',
                      src, re.S)
        return np.array([float(x) for x in
                         re.findall(r'-?[\d.]+(?:[eE]-?\d+)?', m.group(1))])
    bias = float(re.search(r'private const val BIAS = (-?[\d.]+)',
                           src).group(1))
    return arr('WEIGHTS'), bias, arr('MEAN'), arr('SD')


def frozen_check(chunks, data):
    w, bias, mean, sd = load_embedded()
    assert len(w) == len(FEAT_NAMES) == 34, (len(w), len(FEAT_NAMES))
    lab = [c for c in chunks if c['label'] >= 0 and not c['protected']]
    X_new = np.array([c['feats_new'] for c in lab])
    print('== 凍結埋め込み重みとの整合（学習母集団=ラベル付き・非保護）')
    print(f'  ラベル付き n={len(lab)} 新素性0 mean{X_new[:, 0].mean():.6f} '
          f'sd{X_new[:, 0].std():.6f} / Kotlin MEAN[0]={mean[0]:.6f} '
          f'SD[0]={sd[0]:.6f}')
    print(f'  素性1 mean{X_new[:, 1].mean():.6f} (MEAN[1]={mean[1]:.6f}) '
          f'素性2 mean{X_new[:, 2].mean():.6f} (MEAN[2]={mean[2]:.6f}) '
          f'全素性mean最大差{np.abs(X_new.mean(0) - mean).max():.2e}')
    X_old = np.array([c['feats_old'] for c in lab])
    print(f'  旧素性0 mean{X_old[:, 0].mean():.3f} sd{X_old[:, 0].std():.3f} '
          f'（学習分布からのずれ {(X_old[:, 0].mean() - mean[0]) / sd[0]:+.2f}sd） '
          f'素性1 {X_old[:, 1].mean():.3f} 素性2 {X_old[:, 2].mean():.3f}')
    print(f'  margin素性の重み w0={w[0]:+.3f} w1={w[1]:+.3f} w2={w[2]:+.3f}')
    probs = {}
    for key in ('feats_old', 'feats_new'):
        X = np.array([c[key] for c in chunks], dtype=float)
        p = 1 / (1 + np.exp(-(((X - mean) / sd) @ w + bias)))
        probs[key] = {id(c): float(v) for c, v in zip(chunks, p)}
        tag = '旧whole' if key == 'feats_old' else '新span'
        print(f'  [{tag}] p平均{p.mean():.3f} 中央値{np.median(p):.3f} '
              f'p>0.75 {100 * (p > 0.75).mean():.1f}% '
              f'p>0.5 {100 * (p > 0.5).mean():.1f}%')
        for th in (0.75, 0.5):
            cnt = adoption(chunks, probs[key], th)
            print(f'    採用 p>{th}: 直し{cnt[1]}/壊し{cnt[0]}/中立{cnt[-1]} '
                  f'重み付き{cnt[1] - 2 * cnt[0]:+d}（チャンク単位）')
    for th in (0.75, 0.5):
        up = [c for c in chunks if not c['protected']
              and probs['feats_old'][id(c)] <= th
              < probs['feats_new'][id(c)]]
        down = [c for c in chunks if not c['protected']
                and probs['feats_new'][id(c)] <= th
                < probs['feats_old'][id(c)]]
        lab_str = lambda cs: '/'.join(
            f'{n}{sum(1 for c in cs if c["label"] == l)}'
            for l, n in LABELS)
        print(f'  閾値{th}跨ぎ 旧→新で採用化 {len(up)}件({lab_str(up)}) '
              f'採用外化 {len(down)}件({lab_str(down)})')
    print('  文単位（in-sample、新側が学習条件。汎化でなく実機影の動き）')
    for name in ('big', 'mp'):
        fmt_m('古典', sentence_metrics(
            name, data[name],
            {i: it['base'] for i, it in data[name].items()}), name)
        for key, tag in (('feats_old', '旧whole'), ('feats_new', '新span')):
            for th in (0.75, 0.5):
                fmt_m(f'凍結重み {tag} p>{th}', sentence_metrics(
                    name, data[name],
                    chunk_outs(data, name, chunks, probs[key], th)), name)


# ---------- 再学習CV ----------
def retrain_cv(chunks, data, config_name):
    print(f'== 再学習CV [{config_name}] 5-fold×3seed、big+mp合算学習')
    for name in ('big', 'mp'):
        fmt_m('古典', sentence_metrics(
            name, data[name],
            {i: it['base'] for i, it in data[name].items()}), name)
    results = {}
    for key, tag in (('feats_old', '旧whole'), ('feats_new', '新span'),
                     ('feats_old_distill', '旧whole-distill式(上クリップなし)')):
        probs = {seed: cv_probs(chunks, seed, key) for seed in range(3)}
        for th in (0.75, 0.5):
            for name in ('big', 'mp'):
                ms = []
                for seed in range(3):
                    outs = chunk_outs(data, name, chunks, probs[seed], th)
                    results[(key, seed, th, name)] = outs
                    ms.append(sentence_metrics(name, data[name], outs))
                s = (f'  再学習 {tag} p>{th} {name}: '
                     f'exact {rng([m["exact"] for m in ms])} '
                     f'誤{rng([m["err"] for m in ms])} '
                     f'高い{rng([m["high"] for m in ms])} '
                     f'全部かな{rng([m["allkana"] for m in ms])} '
                     f'直し{rng([m["fix"] for m in ms])}/'
                     f'壊し{rng([m["brk"] for m in ms])} '
                     f'重み付き{rng([m["weighted"] for m in ms])} '
                     f'高い救済{rng([m["rescued"] for m in ms])}/'
                     f'新規{rng([m["newhigh"] for m in ms])}')
                if name == 'mp':
                    s += f' 対両側{rng([m["both"] for m in ms])}/126'
                print(s)
        cnt = collections.Counter()
        for seed in range(3):
            for lab, v in adoption(chunks, probs[seed], 0.75).items():
                cnt[lab] += v / 3
        print(f'  チャンク採用 p>0.75 [{tag}] 直し{cnt[1]:.1f}/壊し{cnt[0]:.1f}/'
              f'中立{cnt[-1]:.1f} 重み付き{cnt[1] - 2 * cnt[0]:+.1f}（3seed平均）')
    print('  seed対応差分 新span-旧whole p>0.75'
          '（exact/高い/全部かな/直し/壊し/重み付き）')
    for name in ('big', 'mp'):
        diffs = []
        for seed in range(3):
            m_new = sentence_metrics(
                name, data[name],
                results[('feats_new', seed, 0.75, name)])
            m_old = sentence_metrics(
                name, data[name],
                results[('feats_old', seed, 0.75, name)])
            diffs.append('/'.join(f'{m_new[k] - m_old[k]:+d}' for k in
                                  ('exact', 'high', 'allkana', 'fix',
                                   'brk', 'weighted')))
        print(f'    {name}: ' + '  '.join(diffs))
    # 全データ再学習の margin 素性係数
    lab = [c for c in chunks if c['label'] >= 0 and not c['protected']]
    counts = collections.Counter((c['dataset'], c['id'], c['label'])
                                 for c in lab)
    extra_w = np.array([1.0 / math.sqrt(counts[(c['dataset'], c['id'],
                                                c['label'])]) for c in lab])
    y = np.array([c['label'] for c in lab], dtype=float)
    for key, tag in (('feats_old', '旧whole'), ('feats_new', '新span')):
        X = np.array([c[key] for c in lab], dtype=float)
        w, b, mu, sd = train_weighted_logreg(X, y, extra_w)
        print(f'  全データ再学習 [{tag}] margin係数(標準化後) '
              f'log{w[0]:+.3f} >=500 {w[1]:+.3f} >=2000 {w[2]:+.3f} '
              f'素性0 mean{mu[0]:.3f} sd{sd[0]:.3f} bias{b:+.3f}')


def main():
    configs = [
        ('embedded条件 mp=combined_mp', f'{TOOLS}/eval-out14/combined_mp'),
        ('distill条件 mp=mp_base', f'{TOOLS}/eval-out14/mp_base'),
    ]
    for idx, (config_name, mp_prefix) in enumerate(configs):
        print(f'\n##### {config_name}（big=pool200_big共通）')
        chunks, data, s9_all = load_config(mp_prefix)
        lab = collections.Counter(c['label'] for c in chunks)
        print(f'判別器チャンク {len(chunks)} 直し{lab[1]}/壊し{lab[0]}/'
              f'中立{lab[-1]} 保護{sum(c["protected"] for c in chunks)} '
              f'文全体margin>=1e9 {sum(1 for c in chunks if c["whole"] >= 1e9)}件 '
              f'区間margin cap到達 {sum(1 for c in chunks if c["span"] >= CAP)}件')
        if idx == 0:
            distribution(chunks, '判別器チャンク（extract）')
            marks = mark_like_chunks(data, s9_all)
            mlab = collections.Counter(c['label'] for c in marks)
            print(f'\n印近似母集団 {len(marks)} 直し{mlab[1]}/壊し{mlab[0]}/'
                  f'中立{mlab[-1]} 区間margin fallback(削除chunk等) '
                  f'{sum(c["fallback"] for c in marks)}件 '
                  f'span>=500ゲート不通過 '
                  f'{sum(1 for c in marks if c["span"] < 500)}件')
            distribution(marks, '印近似母集団（文全体>=500、区間記録条件なし）')
            frozen_check(chunks, data)
        retrain_cv(chunks, data, config_name)


if __name__ == '__main__':
    main()
