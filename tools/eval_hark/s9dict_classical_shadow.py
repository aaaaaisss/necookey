#!/usr/bin/env python3
"""影評価: 端末辞書廃止（古典ラティスがS9辞書を直接読む）の可否。

条件（big4000、文脈なし、辞書コスト+接続コストの純Viterbi＝S9のドラフト定義）:
  devsys        端末system辞書から生成したKKL2（前回生成物）
  devcore       端末core（system+補助辞書）生成KKL2 ≒ 現行古典の辞書辺
  s9            S9原版KKL2
  core+s9diff   devcore ∪ (S9にあってdevsysに無い69万辺) ≒ systemをS9に差し替え・補助は維持
  core+s9diff+P 上記の差分辺だけにコスト罰P（固有名詞の暴れ止め）

辺生成はS9 engine.cpp edges() の簡略版: 辞書辺（cost>=32000除外、題名型・記号型・
数字継続の除外は省略）＋1字かな(OOV)＋カタカナ(<=12字)＋非かなパススルー。
数字エッジ・英字エッジ・ユーザー辞書・学習・h57等の後段は全条件で省略（相対比較）。
既定挙動不変。報告用80対・端末ログ原文は使わない。

使い方:
  python3 s9dict_classical_shadow.py [--out DIR]
辞書の場所は環境変数 NK_S9_LEX / NK_DEV_SYS_LEX / NK_DEV_CORE_LEX で差し替え可。
"""
import argparse
import collections
import os
import struct
import sys
import time

import numpy as np

HOME = os.path.expanduser("~")
S9_LEX = os.environ.get("NK_S9_LEX", f"{HOME}/workspace/tools/s9/kkc_lex_v6.bin")
DEV_SYS = os.environ.get(
    "NK_DEV_SYS_LEX", f"{HOME}/workspace/tools/eval-out-s9dict/kkc_lex_device_system.bin")
DEV_CORE = os.environ.get(
    "NK_DEV_CORE_LEX", f"{HOME}/workspace/tools/eval-out-s9dict/kkc_lex_device_core.bin")
BIG = os.path.join(os.path.dirname(os.path.abspath(__file__)), "sets", "big.tsv")
ENG_COST = 32000


def align(off):
    return (off + 7) & ~7


class Lex:
    """KKL2 v1 を読み、読み -> [(表記,lid,rid,cost)] の索引を作る。"""

    def __init__(self, path):
        data = open(path, "rb").read()
        assert data[:4] == b"KKL2", path
        hdr = struct.unpack_from("<13i2q", data, 4)
        (self.ver, self.noun, self.num_arabic, self.num_kanji, self.max_word,
         self.oov, self.kata, self.kata_per, self.pass_cost, self.nconn,
         self.conn16, self.nread, self.nent, nr16, ns16) = hdr
        assert self.ver == 1, f"ver={self.ver} 未対応"
        off = 4 + 13 * 4 + 16
        off = align(off)
        nc = self.nconn * self.nconn
        if self.conn16:
            self.conn = np.frombuffer(data, "<i2", nc, off).astype(np.int32)
            off += nc * 2
        else:
            self.conn = np.frombuffer(data, "<i4", nc, off).copy()
            off += nc * 4
        self.conn = self.conn.reshape(self.nconn, self.nconn)
        off = align(off)
        r_off = np.frombuffer(data, "<u4", self.nread + 1, off)
        off += (self.nread + 1) * 4
        off = align(off)
        e_first = np.frombuffer(data, "<u4", self.nread + 1, off)
        off += (self.nread + 1) * 4
        off = align(off)
        ents = np.frombuffer(
            data, dtype=np.dtype([("soff", "<u4"), ("slen", "<u2"), ("lid", "<u2"),
                                  ("rid", "<u2"), ("pad", "<u2"), ("cost", "<i4")]),
            count=self.nent, offset=off)
        off += self.nent * 16
        off = align(off)
        r_blob = np.frombuffer(data, "<u2", nr16, off)
        off += nr16 * 2
        off = align(off)
        s_blob = np.frombuffer(data, "<u2", ns16, off)

        def u16str(blob, a, b):
            return blob[a:b].tobytes().decode("utf-16-le", "replace")

        self.index = {}
        self.tuples = set()
        for i in range(self.nread):
            reading = u16str(r_blob, int(r_off[i]), int(r_off[i + 1]))
            if not reading or reading[0] in "\x01\x02":
                continue
            lst = self.index.setdefault(reading, [])
            for j in range(int(e_first[i]), int(e_first[i + 1])):
                e = ents[j]
                surf = u16str(s_blob, int(e["soff"]), int(e["soff"]) + int(e["slen"]))
                t = (reading, surf, int(e["lid"]), int(e["rid"]), int(e["cost"]))
                lst.append(t[1:])
                self.tuples.add(t)
        self.path = path


def is_kana(c):
    return ("ぁ" <= c <= "ゖ") or c == "ー" or c == "ゔ"


def to_kata(s):
    return "".join(chr(ord(c) + 0x60) if "ぁ" <= c <= "ゖ" else c for c in s)


class Converter:
    """index: 読み->[(表記,lid,rid,cost,is_diff)]、diff_penalty: 差分辺への罰。"""

    def __init__(self, lex, index, diff_penalty=0):
        self.lex = lex
        self.index = index
        self.diff_penalty = diff_penalty
        self.conn = lex.conn
        self.stats = collections.Counter()

    def edges(self, r):
        L = self.lex
        n = len(r)
        out = []  # (s,e,surf,lid,rid,cost,is_diff)
        for s in range(n):
            if not is_kana(r[s]):
                out.append((s, s + 1, r[s], L.noun, L.noun, L.pass_cost, False))
                continue
            for e in range(s + 1, min(n, s + L.max_word) + 1):
                if not is_kana(r[e - 1]):
                    break
                lst = self.index.get(r[s:e])
                if lst:
                    for surf, lid, rid, cost, is_diff in lst:
                        if cost >= ENG_COST:
                            continue
                        c = cost + (self.diff_penalty if is_diff else 0)
                        out.append((s, e, surf, lid, rid, c, is_diff))
                if e - s == 1:
                    out.append((s, e, r[s], L.noun, L.noun, L.oov, False))
                    if r[s] != "ー":
                        out.append((s, e, to_kata(r[s]), L.noun, L.noun,
                                    L.kata + L.kata_per, False))
                elif e - s <= 12:
                    out.append((s, e, to_kata(r[s:e]), L.noun, L.noun,
                                L.kata + L.kata_per * (e - s), False))
        return out

    def convert(self, r):
        n = len(r)
        E = self.edges(r)
        self.stats["edges"] += len(E)
        self.stats["diff_edges"] += sum(1 for e in E if e[6])
        by_start = collections.defaultdict(list)
        for i, e in enumerate(E):
            by_start[e[0]].append(i)
        INF = float("inf")
        best = [INF] * len(E)
        prev = [-1] * len(E)
        # pos -> {rid: (value, edge_idx)} その位置で終わる最良
        end_best = [dict() for _ in range(n + 1)]
        conn = self.conn
        for s in range(n):
            idxs = by_start.get(s, [])
            if not idxs:
                continue
            if s == 0:
                base_by_lid = {}
                for i in idxs:
                    lid = E[i][3]
                    if lid not in base_by_lid:
                        base_by_lid[lid] = (int(conn[0, lid]), -1)
            else:
                prev_rids = end_best[s]
                if not prev_rids:
                    continue
                base_by_lid = {}
                for lid in {E[i][3] for i in idxs}:
                    bv, bj = INF, -1
                    for rid, (v, j) in prev_rids.items():
                        nv = v + int(conn[rid, lid])
                        if nv < bv:
                            bv, bj = nv, j
                    base_by_lid[lid] = (bv, bj)
            for i in idxs:
                bv, bj = base_by_lid[E[i][3]]
                if bv == INF:
                    continue
                best[i] = bv + E[i][5]
                prev[i] = bj
                d = end_best[E[i][1]]
                rid = E[i][4]
                if rid not in d or best[i] < d[rid][0]:
                    d[rid] = (best[i], i)
        bv, bj = INF, -1
        for rid, (v, j) in end_best[n].items():
            nv = v + int(conn[rid, 0])
            if nv < bv:
                bv, bj = nv, j
        if bj < 0:
            return "", 0
        path = []
        while bj >= 0:
            path.append(bj)
            bj = prev[bj]
        path.reverse()
        self.stats["diff_in_path"] += sum(1 for i in path if E[i][6])
        self.stats["path_len"] += len(path)
        return "".join(E[i][2] for i in path), len(path)


def load_big():
    rows = []
    for line in open(BIG, encoding="utf-8"):
        p = line.rstrip("\n").split("\t")
        if len(p) >= 5:
            rows.append((p[0], p[3], p[4]))  # id, reading, gold
    return rows


def mark_index(lex, diff_tuples=None):
    """lex.index を is_diff 付きに。diff_tuples 指定時はその集合にある辺だけ差分扱い。"""
    out = {}
    for reading, lst in lex.index.items():
        out[reading] = [
            (surf, lid, rid, cost,
             diff_tuples is not None and (reading, surf, lid, rid, cost) in diff_tuples)
            for surf, lid, rid, cost in lst]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=f"{HOME}/workspace/tools/eval-out-s9dict2")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    rows = load_big()
    print(f"big {len(rows)}件", flush=True)

    t0 = time.time()
    devsys = Lex(DEV_SYS)
    devcore = Lex(DEV_CORE)
    s9 = Lex(S9_LEX)
    print(f"lex load {time.time()-t0:.1f}s devsys={devsys.nent} devcore={devcore.nent} "
          f"s9={s9.nent} max_word={s9.max_word} noun={s9.noun} oov={s9.oov} "
          f"kata={s9.kata}+{s9.kata_per}/字 pass={s9.pass_cost}", flush=True)
    assert (devsys.conn == s9.conn).all(), "接続行列が一致しない"

    diff = s9.tuples - devsys.tuples
    print(f"S9差分辺 {len(diff)}", flush=True)

    # core+s9diff 索引: devcore辺 + 差分辺（完全一致の重複は除く）
    merged = mark_index(devcore)
    core_tuples = devcore.tuples
    added = 0
    for reading, surf, lid, rid, cost in diff:
        if (reading, surf, lid, rid, cost) in core_tuples:
            continue
        merged.setdefault(reading, []).append((surf, lid, rid, cost, True))
        added += 1
    print(f"coreへ追加する差分辺 {added}（補助辞書と重なる分を除く）", flush=True)

    conds = [
        ("devsys", Converter(devsys, mark_index(devsys))),
        ("devcore", Converter(devcore, mark_index(devcore))),
        ("s9", Converter(s9, mark_index(s9, diff))),
        ("s9+500", Converter(s9, mark_index(s9, diff), 500)),
        ("s9+1000", Converter(s9, mark_index(s9, diff), 1000)),
        ("s9+2000", Converter(s9, mark_index(s9, diff), 2000)),
        ("core+s9diff", Converter(s9, merged)),
        ("core+s9diff+500", Converter(s9, merged, 500)),
        ("core+s9diff+1000", Converter(s9, merged, 1000)),
        ("core+s9diff+2000", Converter(s9, merged, 2000)),
        ("core+s9diff+4000", Converter(s9, merged, 4000)),
    ]
    results = {}
    for name, conv in conds:
        t0 = time.time()
        exact = allkana = 0
        outs = []
        for _id, reading, gold in rows:
            top, _ = conv.convert(reading)
            outs.append(top)
            exact += top == gold
            allkana += bool(top) and all(is_kana(c) or c in "？?！!、。・ー" for c in top)
        dt = time.time() - t0
        results[name] = outs
        st = conv.stats
        print(f"{name:18s} exact={exact} allkana={allkana} "
              f"edges/文={st['edges']/len(rows):.0f} diff_edges/文={st['diff_edges']/len(rows):.0f} "
              f"diff_in_path合計={st['diff_in_path']} {dt:.1f}s ({dt/len(rows)*1000:.2f}ms/文)",
              flush=True)
        with open(os.path.join(args.out, f"big_{name.replace('+','p')}.out.tsv"), "w",
                  encoding="utf-8") as f:
            for (rid_, reading, gold), top in zip(rows, outs):
                f.write(f"{rid_}\t{reading}\t{gold}\t{top}\n")

    # 対比較: devcore 基準の直し/壊し（壊し2倍）
    base = results["devcore"]
    golds = [g for _, _, g in rows]
    for name, outs in results.items():
        if name == "devcore":
            continue
        fix = sum(1 for b, o, g in zip(base, outs, golds) if b != g and o == g)
        brk = sum(1 for b, o, g in zip(base, outs, golds) if b == g and o != g)
        print(f"vs devcore {name:18s} 直し={fix} 壊し={brk} 重み付き={fix-2*brk}")
    # s9 vs devsys（前回の-66の裏返しを純Viterbiで）
    base = results["devsys"]
    outs = results["s9"]
    fix = sum(1 for b, o, g in zip(base, outs, golds) if b != g and o == g)
    brk = sum(1 for b, o, g in zip(base, outs, golds) if b == g and o != g)
    print(f"s9 vs devsys 直し={fix} 壊し={brk} 重み付き={fix-2*brk}")

    # gold到達可能性: 辞書辺＋かな/カタカナ/パススルーでgoldをタイルできるか。
    # 「辺が無いから落ちる」と「辺はあるがコストで負ける」の切り分け。
    def tileable(index, reading, gold):
        n, m = len(reading), len(gold)
        reach = {(0, 0)}
        for rp in range(n):
            gps = [gp for (r_, gp) in reach if r_ == rp]
            if not gps:
                continue
            for gp in gps:
                if gp >= m:
                    continue
                # パススルー/かな1字
                if gold[gp] == reading[rp]:
                    reach.add((rp + 1, gp + 1))
                if gold[gp] == to_kata(reading[rp]):
                    reach.add((rp + 1, gp + 1))
                for e in range(rp + 1, min(n, rp + s9.max_word) + 1):
                    if not is_kana(reading[e - 1]):
                        break
                    # カタカナ辺
                    kata = to_kata(reading[rp:e])
                    if gold.startswith(kata, gp):
                        reach.add((e, gp + len(kata)))
                    for surf, lid, rid, cost, _ in index.get(reading[rp:e], []):
                        if cost < ENG_COST and gold.startswith(surf, gp):
                            reach.add((e, gp + len(surf)))
        return (n, m) in reach

    for name, index in [("devsys", mark_index(devsys)), ("s9", mark_index(s9, diff))]:
        t = sum(tileable(index, r, g) for _, r, g in rows)
        print(f"goldタイル可 {name}: {t}/{len(rows)}")


if __name__ == "__main__":
    main()
