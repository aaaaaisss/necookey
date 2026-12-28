#!/usr/bin/env python3
"""Exner LM v1 (ONNX edge scorer) offline eval for necookey.

Input construction is reverse-engineered from the model card:
  [CLS] context tokens [SEP] draft tokens [SEP] reading chars
  align: draft-word index for draft tokens and reading chars, -1 elsewhere
  edge_s/edge_e: sequence indices of the reading span
  word_ids/word_mask: tokenized edge surfaces, edge_w: word index per edge
Validated by context flip on a homophone pair (hashi bridge/chopsticks).

Edges/draft come from RootMeasure segments.tsv (pool-derived segments;
draft = bestPoolRank 0 tiling). This is NOT the full dictionary lattice,
so recall is capped by the classical pool segments.
"""
import csv, json, os, sys, time
from collections import defaultdict

sys.path.insert(0, os.path.expanduser('~/.local/lib/python3.12/site-packages'))
import numpy as np
import onnxruntime as ort

MODEL_DIR = os.path.expanduser(os.environ.get('EXNER_DIR', '~/workspace/tools/exner'))
CLS, SEP, PAD = 6, 4, 3

_tok = json.load(open(os.path.join(MODEL_DIR, 'tokenizer.json')))
_vocab = {t: i for i, (t, s) in enumerate(_tok['model']['vocab'])}
_uscore = {t: s for t, s in _tok['model']['vocab']}
_maxlen = max(len(t) for t in _vocab)
_enc_cache = {}

def encode(text):
    if text in _enc_cache:
        return _enc_cache[text]
    text = text.replace(' ', '▁')
    n = len(text)
    best = [-1e18] * (n + 1); best[0] = 0; back = [None] * (n + 1)
    for i in range(n):
        if best[i] <= -1e17:
            continue
        for j in range(i + 1, min(n, i + _maxlen) + 1):
            piece = text[i:j]
            if piece in _vocab:
                v = best[i] + _uscore[piece]
                if v > best[j]:
                    best[j] = v; back[j] = (i, _vocab[piece])
        v = best[i] - 20
        if v > best[i + 1]:
            best[i + 1] = v; back[i + 1] = (i, 0)
    ids = []; j = n
    while j > 0:
        i, tid = back[j]; ids.append(tid); j = i
    ids = ids[::-1]
    _enc_cache[text] = ids
    return ids

class Exner:
    def __init__(self):
        opts = ort.SessionOptions()
        self.sess = ort.InferenceSession(
            os.path.join(MODEL_DIR, 'model.int8.onnx'),
            sess_options=opts, providers=['CPUExecutionProvider'])
        cfg = json.load(open(os.path.join(MODEL_DIR, 'exner-lm.json')))
        self.ctx_tokens = cfg['ctx_tokens']; self.ctx_chars = cfg['ctx_chars']
        self.cost_scale = cfg['cost_scale']
        self.fallback_bias = cfg['fallback_bias']
        self.draft_bias = cfg['draft_bias']

    def edge_scores(self, ctx, draft, reading, edges):
        ctx = ctx[-self.ctx_chars:] if ctx else ''
        ctx_ids = encode(ctx)[-self.ctx_tokens:] if ctx else []
        draft_ids, draft_align = [], []
        for wi, (s, e, surf) in enumerate(draft):
            ids = encode(surf); draft_ids += ids; draft_align += [wi] * len(ids)
        reading_ids = [_vocab.get(c, 0) for c in reading]
        reading_align = []
        for pos in range(len(reading)):
            wi = -1
            for k, (s, e, surf) in enumerate(draft):
                if s <= pos < e:
                    wi = k
            reading_align.append(wi)
        ids = [CLS] + ctx_ids + [SEP] + draft_ids + [SEP] + reading_ids
        align = [-1] * (1 + len(ctx_ids) + 1) + draft_align + [-1] + reading_align
        roff = 1 + len(ctx_ids) + 1 + len(draft_ids) + 1
        words = sorted(set(surf for _, _, surf in edges))
        widx = {w: i for i, w in enumerate(words)}
        wids = [encode(w) for w in words]
        L = max(len(x) for x in wids)
        word_ids = np.full((len(words), L), PAD, dtype=np.int64)
        word_mask = np.zeros((len(words), L), dtype=np.float32)
        for i, x in enumerate(wids):
            word_ids[i, :len(x)] = x; word_mask[i, :len(x)] = 1
        feed = {
            'input_ids': np.array([ids], dtype=np.int64),
            'align': np.array([align], dtype=np.int64),
            'edge_s': np.array([roff + s for s, e, _ in edges], dtype=np.int64),
            'edge_e': np.array([roff + e - 1 for s, e, _ in edges], dtype=np.int64),
            'word_ids': word_ids, 'word_mask': word_mask,
            'edge_w': np.array([widx[surf] for _, _, surf in edges], dtype=np.int64),
        }
        return self.sess.run(None, feed)[0]

def viterbi(reading, edges, scores):
    n = len(reading)
    best = [-1e18] * (n + 1); best[0] = 0; back = [None] * (n + 1)
    by_start = defaultdict(list)
    for (s, e, surf), sc in zip(edges, scores):
        by_start[s].append((e, surf, sc))
    for i in range(n):
        if best[i] <= -1e17:
            continue
        for e, surf, sc in by_start[i]:
            v = best[i] + sc
            if v > best[e]:
                best[e] = v; back[e] = (i, surf)
    if back[n] is None:
        return None, None
    parts = []; j = n
    while j > 0:
        i, surf = back[j]; parts.append(surf); j = i
    return ''.join(parts[::-1]), best[n]

def load_segments(path):
    by = defaultdict(list)
    for s in csv.DictReader(open(path), delimiter='\t'):
        by[s['id']].append(s)
    return by

def draft_and_edges(segs):
    draft = sorted([(int(s['start']), int(s['end']), s['surface'])
                    for s in segs if s['bestPoolRank'] == '0'])
    seen = {}
    for s in segs:
        key = (int(s['start']), int(s['end']), s['surface'])
        seen[key] = s
    edges = sorted(seen.keys())
    return draft, edges, seen

def main():
    mode = sys.argv[1]  # mp | big
    ex = Exner()
    if mode == 'mp':
        rows = list(csv.DictReader(open(os.path.expanduser(
            '~/workspace/tools/eval-out6/minimal_pairs_tune.tsv')), delimiter='\t'))
        segs = load_segments(os.path.expanduser(
            '~/workspace/tools/eval-out6/mp_tune_base.segments.tsv'))
    else:
        rows = list(csv.DictReader(open(os.path.expanduser(
            '~/workspace/tools/eval-out14/big1000.tsv')), delimiter='\t'))
        segs = load_segments(os.path.expanduser(
            '~/workspace/tools/eval-out14/big1000_base.segments.tsv'))
    conds = {
        'none': lambda r: '',
        'left': lambda r: r.get('context', ''),
        'leftscreen': lambda r: (r.get('screen', '') + r.get('context', '')),
    }
    for cond, ctxfn in conds.items():
        for bias in (False, True):
            t0 = time.time(); results = {}
            for r in rows:
                if r['id'] not in segs:
                    continue
                draft, edges, seen = draft_and_edges(segs[r['id']])
                sc = ex.edge_scores(ctxfn(r), draft, r['reading'], edges)
                if bias:
                    draftset = set(draft)
                    sc = [float(x) + (ex.draft_bias if e in draftset else 0)
                          + (ex.fallback_bias if e[2] == r['reading'][e[0]:e[1]] else 0)
                          for x, e in zip(sc, edges)]
                out, _ = viterbi(r['reading'], edges, [float(x) for x in sc])
                results[r['id']] = out
            dt = time.time() - t0
            if mode == 'mp':
                main_rows = [r for r in rows if r['subtype'] != 'notation']
                ok = sum(results[r['id']] == r['expected'] for r in main_rows)
                pairs = defaultdict(list)
                for r in main_rows:
                    pairs[r['pair_id']].append(results[r['id']] == r['expected'])
                both = sum(all(v) for v in pairs.values())
                bykind = {}
                for kind in ('screen', 'left', 'intra'):
                    kr = [r for r in main_rows if r['kind'] == kind]
                    kp = defaultdict(list)
                    for r in kr:
                        kp[r['pair_id']].append(results[r['id']] == r['expected'])
                    bykind[kind] = f"{sum(all(v) for v in kp.values())}/{len(kp)}"
                rival = sum(results[r['id']] == r['rivals'] for r in main_rows)
                print(f"{cond} bias={bias}: items {ok}/{len(main_rows)} "
                      f"pairs {both}/{len(pairs)} {bykind} rival {rival} "
                      f"{dt:.1f}s {dt/len(rows)*1000:.0f}ms/item")
            else:
                ok = sum(results[r['id']] == r['expected'] for r in rows if r['id'] in results)
                print(f"{cond} bias={bias}: exact {ok}/{len(results)} "
                      f"{dt:.1f}s {dt/max(len(results),1)*1000:.0f}ms/item")

if __name__ == '__main__':
    main()
