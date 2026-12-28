#!/usr/bin/env python3
"""教師つき品詞・口語形別コスト校正の小実験（2026-12-28）。

一様な倍率校正（conn/word/syso）は全方向マイナスだった（root-measure-report）。
次は「品詞・出典・表記型・口語形ごとにオフセットを教師で決める」形が伸びるかを、
ラティス記録（RootMeasureTest NK_ROOT_LATTICEDUMP=1）上の DP で切り分ける。

形:
  経路コスト = Σ(adjustedScore + 接続コスト) + Σ w·φ(ノード, 直前ノード)
  φ は品詞（id.def の大分類/中分類）・出典・合成属性（attr ビット）・表記型・
  読み長・口語形パターン・品詞対。w は構造化パーセプトロン（平均化、L2 収縮、
  オフセット上限つき）で、正解経路が予測経路より安くなるよう学ぶ。
  壊し2倍の考え方は、予測が正解だった文を壊す更新を重くする形では入れていない
  （まず伸びるかどうかの切り分け。既定オン判断には使わない）。

注意:
  DP は adjustedScore+接続のみで、LatticeLmCost・PosPairPenalty・ContextRules 等の
  辺コストを含まない。まず DP 1位と本番ラティス1位（stages.tsv）の一致率で
  近似の忠実度を出す。一致が低ければ、ここで学んだオフセットは本番へ移らない。
  合成ノードの出典は attr ビット（方言活用・ウ音便・長音・連用移動・算用数字）で
  分かる分だけ。SupplementLexicon / KanaDialectNodes 等は出典タグが無く、
  口語形パターン（読み・表記の末尾）で代理する。本番化にはノードへの
  provenance タグ追加が先（設計は root-measure-report 参照）。

使い方: pos_calib.py SET.tsv DUMP_PREFIX [STAGES_PREFIX]
  SET は id/split/ctx/reading/gold|alt... 形式。報告用候補は使わないこと。
"""
import collections
import hashlib
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'eval_border'))
from ev2 import lenient_eq

REPO = os.path.expanduser('~/workspace/projects/necookey-hark')

ATTR_NAMES = {1: 'starts_particle', 1 << 8: 'dialect_inflection', 1 << 9: 'u_onbin',
              1 << 10: 'long_vowel', 1 << 11: 'renyou_motion', 1 << 12: 'arabic_numeral'}

# 口語形パターン（読み末尾）。合成ノードにタグが無い分の代理。
COLLOQUIAL = ['んだけど', 'んだよね', 'んだよ', 'んだね', 'じゃん', 'ちゃう', 'ちゃった',
              'てる', 'てた', 'てく', 'てきた', 'だよ', 'だね', 'よね', 'かも', 'かな',
              'っす', 'すか', 'ねえ', 'なあ', 'わよ', 'のさ', 'んだ', 'けど', 'からさ',
              'みたい', 'っぽい', 'すぎ', 'ばかり', 'くらい', 'ほど', 'なんて']


def load_pos():
    pos = {}
    for line in open(os.path.join(REPO, 'app/src/main/assets/id.def'), encoding='utf-8'):
        m = re.match(r'(\d+) (.+)', line.strip())
        if m:
            f = m.group(2).split(',')
            pos[int(m.group(1))] = (f[0], f[0] + '/' + (f[1] if len(f) > 1 else '*'))
    return pos


POS = load_pos()


def surface_type(s):
    if not s:
        return 'empty'
    if all('ぁ' <= c <= 'ゖ' or c == 'ー' for c in s):
        return 'hiragana'
    if all('ァ' <= c <= 'ヺ' or c == 'ー' for c in s):
        return 'katakana'
    if any(c.isdigit() for c in s):
        return 'digit'
    if any('一' <= c <= '鿿' or c == '々' for c in s):
        return 'kanji_kana' if any('ぁ' <= c <= 'ゖ' for c in s) else 'kanji'
    return 'other'


def node_feats(node, prev, groups):
    feats = []
    coarse, mid = POS.get(node['l'], ('?', '?'))
    if 'pos' in groups:
        feats.append('pos=' + coarse)
        feats.append('pos2=' + mid)
    if 'source' in groups:
        feats.append('src=' + node['source'])
        for bit, name in ATTR_NAMES.items():
            if node['attr'] & bit:
                feats.append('attr=' + name)
    if 'type' in groups:
        feats.append('type=' + surface_type(node['surface']))
        feats.append('len=' + str(min(len(node['reading']), 6)))
        feats.append('pos_type=' + coarse + ':' + surface_type(node['surface']))
    if 'colloquial' in groups:
        for pat in COLLOQUIAL:
            if node['reading'].endswith(pat) and len(node['reading']) > len(pat):
                feats.append('col=' + pat)
                break
        if 'ー' in node['reading']:
            feats.append('col=long_vowel_reading')
    if 'pair' in groups and prev is not None:
        pcoarse, _ = POS.get(prev['r'], ('?', '?'))
        feats.append('pair=' + pcoarse + '>' + coarse)
    return feats


def load_set(path):
    rows = {}
    for line in open(path, encoding='utf-8'):
        c = line.rstrip('\n').split('\t')
        if len(c) < 5 or c[0] == 'id' or not c[3]:
            continue
        golds = [g for g in c[4].split('|') if g and g != '-']
        if golds:
            rows[c[0]] = dict(reading=c[3], golds=golds)
    return rows


def load_dump(prefix):
    nodes = collections.defaultdict(list)
    bos = {}
    for line in open(prefix + '.lattice.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) < 11 or f[0] == 'id':
            continue
        if f[9] == 'BOS':
            bos[f[0]] = dict(start=-1, end=0, reading='', surface='BOS', cost=0,
                             l=int(f[6]), r=int(f[7]), source='BOS', attr=0)
            continue
        if f[9] == 'EOS':
            continue
        nodes[f[0]].append(dict(start=int(f[1]), end=int(f[2]), reading=f[3], surface=f[4],
                                cost=int(f[5]), l=int(f[6]), r=int(f[7]), source=f[8],
                                attr=int(f[11]) if len(f) > 11 else 0))
    # DP 高速化の剪定: 同じ区間・表記は最安だけ、区間ごとに安い順 24 本まで。
    # 正解到達率への影響は base の reachable で確認する。
    for i, lst in nodes.items():
        best = {}
        for n in lst:
            k = (n['start'], n['end'], n['surface'], n['l'], n['r'])
            if k not in best or n['cost'] < best[k]['cost']:
                best[k] = n
        by_span = collections.defaultdict(list)
        for n in best.values():
            by_span[(n['start'], n['end'])].append(n)
        nodes[i] = [n for span in by_span.values()
                    for n in sorted(span, key=lambda x: x['cost'])[:24]]
    conn = collections.defaultdict(dict)
    for line in open(prefix + '.conn.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if len(f) >= 4 and f[0] != 'id':
            conn[f[0]][(int(f[1]), int(f[2]))] = int(f[3])
    return nodes, bos, conn


_BY_START = {}


def by_start_of(nodes):
    key = id(nodes)
    hit = _BY_START.get(key)
    if hit is None:
        hit = collections.defaultdict(list)
        for n in nodes:
            hit[n['start']].append(n)
        _BY_START[key] = hit
    return hit


def feats_of(node, prev, groups):
    # 基本素性はノードに保持（キャッシュ辞書はメモリを食う）。品詞対だけ都度作る。
    key = '_f_' + '_'.join(sorted(groups - {'pair'}))
    hit = node.get(key)
    if hit is None:
        hit = node_feats(node, None, groups - {'pair'})
        node[key] = hit
    if 'pair' in groups and prev is not None:
        pcoarse = POS.get(prev['r'], ('?',))[0]
        coarse = POS.get(node['l'], ('?',))[0]
        return hit + ['pair=' + pcoarse + '>' + coarse]
    return hit


def best_path(reading_len, nodes, bos, conn, w, groups):
    """DP 最安経路。戻り値 (表記, コスト, ノード列)。"""
    by_start = by_start_of(nodes)
    # 状態は位置ごとの最良（直前ノードで品詞対素性が変わるため、位置×直前品詞で持つ）
    # 近似として位置ごとに上位 K 状態を残す。
    K = 8
    states = {0: [(0.0, bos, [])]}  # pos -> [(cost, last_node, path)]
    for pos in range(reading_len + 1):
        cur = states.get(pos)
        if not cur:
            continue
        cur.sort(key=lambda x: x[0])
        states[pos] = cur[:K]
        for cost, prev, path in states[pos]:
            for n in by_start.get(pos, []):
                c = cost + conn.get((prev['r'], n['l']), 13000) + n['cost']
                if w:
                    c += sum(w.get(f, 0.0) for f in feats_of(n, prev, groups))
                states.setdefault(n['end'], []).append((c, n, path + [n]))
    fin = states.get(reading_len)
    if not fin:
        return None, None, None
    cost, _, path = min(fin, key=lambda x: x[0])
    return ''.join(n['surface'] for n in path), cost, path


def gold_path(reading_len, nodes, bos, conn, gold, w, groups):
    """表記が gold になる最安経路（無ければ None）。"""
    by_start = by_start_of(nodes)
    # 状態 (読み位置, gold位置)
    states = {(0, 0): (0.0, bos, [])}
    for pos in range(reading_len + 1):
        for (p, g), (cost, prev, path) in [(k, v) for k, v in states.items() if k[0] == pos]:
            for n in by_start.get(pos, []):
                if not gold.startswith(n['surface'], g):
                    continue
                c = cost + conn.get((prev['r'], n['l']), 13000) + n['cost']
                if w:
                    c += sum(w.get(f, 0.0) for f in feats_of(n, prev, groups))
                key = (n['end'], g + len(n['surface']))
                if key not in states or c < states[key][0]:
                    states[key] = (c, n, path + [n])
    hit = states.get((reading_len, len(gold)))
    if hit is None:
        return None, None
    return hit[0], hit[2]


def phi(path, bos, groups):
    out = collections.Counter()
    prev = bos
    for n in path:
        for f in feats_of(n, prev, groups):
            out[f] += 1
        prev = n
    return out


def train(rows, ids, nodes, bos, conn, groups,
          epochs=int(os.environ.get('POS_CALIB_EPOCHS', '3')),
          lr=float(os.environ.get('POS_CALIB_LR', '10')),
          l2=float(os.environ.get('POS_CALIB_L2', '0.999')),
          cap=float(os.environ.get('POS_CALIB_CAP', '1000'))):
    w = collections.defaultdict(float)
    avg = collections.defaultdict(float)
    steps = 0
    for ep in range(epochs):
        for i in ids:
            r = rows[i]
            pred, _, ppath = best_path(len(r['reading']), nodes[i], bos[i], conn[i], w, groups)
            if pred is None or any(lenient_eq(pred, g) for g in r['golds']):
                continue  # 表記ゆれで正しい予測を罰しない
            # 正解経路は代替表記のうち最安のもの
            best = None
            for g in r['golds']:
                gc, gpath = gold_path(len(r['reading']), nodes[i], bos[i], conn[i], g, w, groups)
                if gc is not None and (best is None or gc < best[0]):
                    best = (gc, gpath)
            if best is None:
                continue
            steps += 1
            pp, gp = phi(ppath, bos[i], groups), phi(best[1], bos[i], groups)
            for f in set(pp) | set(gp):
                d = pp.get(f, 0) - gp.get(f, 0)
                if d:
                    w[f] = max(-cap, min(cap, w[f] * l2 + lr * d))
        for f, v in w.items():
            avg[f] += v
    if epochs:
        for f in avg:
            avg[f] /= epochs
    return dict(avg)


def evaluate(rows, ids, nodes, bos, conn, w, groups):
    exact = lenient = reachable = n = 0
    margins = []
    for i in ids:
        r = rows[i]
        pred, pcost, _ = best_path(len(r['reading']), nodes[i], bos[i], conn[i], w, groups)
        if pred is None:
            continue
        n += 1
        if pred in r['golds']:
            exact += 1
        if any(lenient_eq(pred, g) for g in r['golds']):
            lenient += 1
        gc = None
        for g in r['golds']:
            c, _ = gold_path(len(r['reading']), nodes[i], bos[i], conn[i], g, w, groups)
            if c is not None and (gc is None or c < gc):
                gc = c
        if gc is not None:
            reachable += 1
            margins.append(gc - pcost)
    margins.sort()
    med = margins[len(margins) // 2] if margins else 0
    return dict(n=n, exact=exact, lenient=lenient, reachable=reachable, margin_med=med)


def main():
    set_path, prefix = sys.argv[1], sys.argv[2]
    stages_prefix = sys.argv[3] if len(sys.argv) > 3 else prefix
    rows = load_set(set_path)
    nodes, bos, conn = load_dump(prefix)
    ids = [i for i in rows if i in nodes and i in bos]
    print(f'rows={len(rows)} with_lattice={len(ids)}', flush=True)

    # 忠実度: DP 1位 vs 本番ラティス1位
    try:
        lat_top = {}
        for line in open(stages_prefix + '.stages.tsv', encoding='utf-8'):
            f = line.rstrip('\n').split('\t')
            if len(f) > 2 and f[0] != 'id':
                lat_top[f[0]] = f[2]
        agree = tot = 0
        for i in ids:
            if i not in lat_top:
                continue
            pred, _, _ = best_path(len(rows[i]['reading']), nodes[i], bos[i], conn[i], {}, set())
            tot += 1
            agree += pred == lat_top[i]
        print(f'DP fidelity vs production lattice top: {agree}/{tot} ({agree/max(tot,1):.1%})')
    except FileNotFoundError:
        print('stages.tsv not found; fidelity skipped')

    base = evaluate(rows, ids, nodes, bos, conn, {}, set())
    print('base DP:', base, flush=True)

    def fold(i):
        return int(hashlib.sha256(i.encode()).hexdigest(), 16) % 5

    models = [
        ('pos', {'pos'}),
        ('pos+source+type', {'pos', 'source', 'type'}),
        ('pos+source+type+colloquial', {'pos', 'source', 'type', 'colloquial'}),
        ('all+pair', {'pos', 'source', 'type', 'colloquial', 'pair'}),
    ]
    only = os.environ.get('POS_CALIB_MODEL')
    if only:
        models = [m for m in models if m[0] == only]
    for name, groups in models:
        agg = collections.Counter()
        for k in range(5):
            tr = [i for i in ids if fold(i) != k]
            te = [i for i in ids if fold(i) == k]
            w = train(rows, tr, nodes, bos, conn, groups)
            ev = evaluate(rows, te, nodes, bos, conn, w, groups)
            agg.update(ev)
        print(f'CV {name}: exact={agg["exact"]}/{agg["n"]} lenient={agg["lenient"]} '
              f'reachable={agg["reachable"]} (base exact={base["exact"]} lenient={base["lenient"]})')

    if only and only != 'pos+source+type+colloquial':
        return
    # 全データ学習の大きいオフセット（解釈用）
    w = train(rows, ids, nodes, bos, conn, {'pos', 'source', 'type', 'colloquial'})
    top = sorted(w.items(), key=lambda x: -abs(x[1]))[:25]
    print('largest offsets (all-data, pair model):')
    for f, v in top:
        print(f'  {f}: {v:+.0f}')


if __name__ == '__main__':
    main()
