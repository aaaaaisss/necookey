#!/usr/bin/env python3
"""入力側シミュレーション: 修正検出の誤判定 + キー形状学習の到達可能改善。

対象コード（作業中版、2026-12-28 時点の未コミット版を含む）:
  custom_keyboard/.../view/KeyCorrectionDetector.kt
  custom_keyboard/.../view/AdaptiveKeyShape.kt
  custom_keyboard/.../view/FlickKeyboardView.kt (evidenceUp / findTargetView)

合成データのみ。端末ログ・報告用80対は使わない。
分布パラメータは「ありそうな値」の仮定であり、実測ではない。
絶対値より、条件を変えたときの相対変化（トレードオフ）を見るためのもの。

使い方: python3 tools/input_side_sim/sim.py [--quick]
"""
import math
import random
import sys
from dataclasses import dataclass, field

QUICK = "--quick" in sys.argv
SEED = 20261228

# ============================================================
# Part A: KeyCorrectionDetector の忠実移植 (+ 安全化バリアント)
# ============================================================
FLICK_THRESHOLD = 0.25
BASE_ANGLE = {"RIGHT": 0.0, "BOTTOM_RIGHT": 35.0, "BOTTOM": 90.0,
              "BOTTOM_LEFT": 125.0, "LEFT": 180.0, "TOP_LEFT": -125.0,
              "TOP": -90.0, "TOP_RIGHT": -35.0, "TAP": 0.0}
CARDINAL4 = ["LEFT", "TOP", "RIGHT", "BOTTOM"]


def fixed_cardinal(dx, dy, threshold=FLICK_THRESHOLD):
    if math.hypot(dx, dy) < threshold:
        return "TAP"
    ang = math.degrees(math.atan2(dy, dx))
    return max(CARDINAL4, key=lambda d: math.cos(math.radians(ang - BASE_ANGLE[d])))


@dataclass
class Gesture:
    key_id: str | None
    is_kana: bool
    is_delete: bool
    cx: float
    cy: float
    tx: float
    ty: float
    fdx: float = 0.0
    fdy: float = 0.0
    dur_ms: int = 80
    up_ms: int = 0

    @property
    def direction(self):
        return fixed_cardinal(self.fdx, self.fdy)


@dataclass
class DetectorCfg:
    """現行値が既定。バリアントはここを変える。"""
    delete_window_ms: int = 1500
    retype_window_ms: int = 2500
    delete_max_dur_ms: int = 400
    neighbor_max_dist: float = 1.6
    boundary_proj_min: float = 0.25
    dir_diff_range: tuple = (20.0, 70.0)     # 同キー方向違いの証拠
    tap_dist_range: tuple = (0.6, 1.8)       # FLICK_THRESHOLD 倍率
    fix_stale_prev: bool = False             # 削除済み文字を prevKana に残さない
    prev_preserve: bool = False              # 1回削除では実際に残る前文字を保持(実装版)
    candidate_reset: bool = False            # 候補バー操作を介入として渡す(要呼出側変更)
    require_retype_centered: float | None = None  # 打ち直しタッチの中心距離上限
    strict_projection: bool = False   # OR条件(打ち直し先中心から1.0以内)を外す
    neighbor_same_direction: bool = False  # 隣キー教師は元と打ち直しの方向一致を要求


class Detector:
    """KeyCorrectionDetector.kt の移植。状態遷移・条件は原文どおり。"""

    def __init__(self, cfg=DetectorCfg()):
        self.cfg = cfg
        self.last = None
        self.prev = None
        self.deleted_at = None
        self.second_deleted_at = None

    def on_gesture(self, g):
        cfg = self.cfg
        pending, deleted_at = self.last, self.deleted_at
        if g.is_delete:
            ok = (pending is not None and deleted_at is None
                  and 0 <= g.up_ms - pending.up_ms <= cfg.delete_window_ms
                  and g.dur_ms <= cfg.delete_max_dur_ms
                  and math.hypot(g.fdx, g.fdy) < FLICK_THRESHOLD)
            if ok:
                self.deleted_at = g.up_ms
                return None
            ok2 = (pending is not None and deleted_at is not None
                   and self.second_deleted_at is None and self.prev is not None
                   and 0 <= g.up_ms - deleted_at <= cfg.delete_window_ms
                   and g.dur_ms <= cfg.delete_max_dur_ms
                   and math.hypot(g.fdx, g.fdy) < FLICK_THRESHOLD)
            if ok2:
                self.second_deleted_at = g.up_ms
                return None
            self.last = self.prev = None
            self.deleted_at = self.second_deleted_at = None
            return None
        if g.is_kana and g.key_id is not None:
            if pending is not None and self.second_deleted_at is not None and self.prev is not None:
                teacher = self._evaluate(self.prev, self.second_deleted_at, g)
            elif pending is not None and deleted_at is not None:
                teacher = self._evaluate(pending, deleted_at, g)
            else:
                teacher = None
            # 原文: prevKana = pending（削除済みの元文字が残る）
            if cfg.prev_preserve and self.second_deleted_at is not None:
                self.prev = None          # 2回削除: 両方消えた
            elif cfg.prev_preserve and deleted_at is not None:
                pass                      # 1回削除: 元の prev が実際に残る
            elif cfg.fix_stale_prev and deleted_at is not None:
                self.prev = None
            else:
                self.prev = pending
            self.last = g
            self.deleted_at = self.second_deleted_at = None
            return teacher
        # 確定・変換・カーソル等
        self.last = self.prev = None
        self.deleted_at = self.second_deleted_at = None
        return None

    def _evaluate(self, original, deleted_at, retype):
        cfg = self.cfg
        if not (0 <= retype.up_ms - deleted_at <= cfg.retype_window_ms):
            return None
        if cfg.require_retype_centered is not None:
            if math.hypot(retype.tx - retype.cx, retype.ty - retype.cy) > cfg.require_retype_centered:
                return None
        same_key = original.key_id == retype.key_id
        if same_key and original.direction == retype.direction:
            return None
        if (cfg.neighbor_same_direction and not same_key
                and original.direction != retype.direction):
            return None
        center_dist = math.hypot(retype.cx - original.cx, retype.cy - original.cy)
        if not same_key and center_dist > cfg.neighbor_max_dist:
            return None
        if same_key:
            evidence = self._dir_evidence(original, retype.direction)
        else:
            tox, toy = retype.cx - original.cx, retype.cy - original.cy
            ln = math.hypot(tox, toy)
            if ln == 0:
                evidence = False
            else:
                proj = ((original.tx - original.cx) * tox
                        + (original.ty - original.cy) * toy) / ln
                evidence = proj > cfg.boundary_proj_min or (
                    not cfg.strict_projection
                    and math.hypot(original.tx - retype.cx,
                                   original.ty - retype.cy) < 1.0)
        if not evidence:
            return None
        return {"intended": retype.key_id, "same_key": same_key,
                "dx": original.tx - retype.cx, "dy": original.ty - retype.cy}

    def _dir_evidence(self, original, intended):
        cfg = self.cfg
        dist = math.hypot(original.fdx, original.fdy)
        if original.direction == "TAP" or intended == "TAP":
            lo, hi = cfg.tap_dist_range
            return FLICK_THRESHOLD * lo <= dist <= FLICK_THRESHOLD * hi
        ang = math.degrees(math.atan2(original.fdy, original.fdx))
        diff = abs(ang - BASE_ANGLE[intended])
        if diff > 180:
            diff = 360 - diff
        lo, hi = cfg.dir_diff_range
        return lo <= diff <= hi


# ---- 合成エピソード生成 ----
# キー配置: 元キー中心 (0,0)、隣キー中心 (1,0)、次キー (2,0) 等。単位=キー寸法。
def kana(key, cx, dx=0.0, dy=0.0, fdx=0.0, fdy=0.0, up=0):
    return Gesture(key, True, False, cx, 0.0, cx + dx, dy, fdx, fdy, 80, up)


def delete(up, dur=80):
    return Gesture("delete_key", False, True, 4.0, 0.0, 4.0, 0.0, 0, 0, dur, up)


def other(up):
    """候補バー選択・確定など。現行呼出側では検出器に渡らない。"""
    return Gesture(None, False, False, 0, 0, 0, 0, 0, 0, 80, up)


def flick_vec(angle_deg, length):
    r = math.radians(angle_deg)
    return length * math.cos(r), length * math.sin(r)


def gen_episode(name, rng):
    """(gestures, is_true_correction) を返す。時刻は ms。"""
    g = rng.gauss
    # 削除までの遅れ: 気づいて消すまで。中央値 ~500ms の対数正規もどき
    def notice_delay(median=500):
        return int(max(120, rng.lognormvariate(math.log(median), 0.55)))

    def retype_delay(median=450):
        return int(max(150, rng.lognormvariate(math.log(median), 0.5)))

    if name == "T1_neighbor_miss":
        # 隣キー狙いが境界の手前(元キー右寄り)に落ちた本物のミス
        dx = min(0.49, max(0.05, g(0.38, 0.10)))
        t1 = notice_delay(); t2 = t1 + retype_delay()
        return [kana("A", 0, dx, g(0, 0.18), up=0), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], True
    if name == "T2_neighbor_miss_center_landing":
        # 狙いは隣だがタッチが元キー中心付近に落ちた大きなミス(証拠なし)
        dx = g(0.05, 0.15)
        t1 = notice_delay(); t2 = t1 + retype_delay()
        return [kana("A", 0, dx, g(0, 0.18), up=0), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], True
    if name == "T3_direction_miss":
        # 右フリック狙いが境界(45°)の向こう -50°付近で上判定
        ang = g(-52, 9)
        while ang > -46:  # 上判定にならなければ修正エピソード自体が起きない
            ang = g(-52, 9)
        fx, fy = flick_vec(ang, rng.uniform(0.4, 0.7))
        rx, ry = flick_vec(g(0, 10), rng.uniform(0.4, 0.7))
        t1 = notice_delay(); t2 = t1 + retype_delay()
        return [kana("A", 0, g(0, 0.15), g(0, 0.15), fx, fy, up=0), delete(t1),
                kana("A", 0, g(0, 0.15), g(0, 0.15), rx, ry, up=t2)], True
    if name == "T4_weak_flick_tap":
        # フリック狙いが弱くてタップ判定
        dist = rng.uniform(0.08, 0.24)
        fx, fy = flick_vec(g(0, 12), dist)
        rx, ry = flick_vec(g(0, 10), 0.55)
        t1 = notice_delay(); t2 = t1 + retype_delay()
        return [kana("A", 0, g(0, 0.15), g(0, 0.15), fx, fy, up=0), delete(t1),
                kana("A", 0, g(0, 0.15), g(0, 0.15), rx, ry, up=t2)], True
    if name == "T5_two_char_delayed_notice":
        dx = min(0.49, max(0.05, g(0.38, 0.10)))
        t = 280  # 2文字目
        t1 = t + notice_delay(600); t2 = t1 + 300; t3 = t2 + retype_delay()
        return [kana("A", 0, dx, g(0, 0.18), up=0),
                kana("C", 2, g(0, 0.18), g(0, 0.18), up=t),
                delete(t1), delete(t2),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t3)], True
    if name == "T6_slow_notice":
        dx = min(0.49, max(0.05, g(0.38, 0.10)))
        t1 = int(rng.uniform(1600, 3500)); t2 = t1 + retype_delay()
        return [kana("A", 0, dx, g(0, 0.18), up=0), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], True
    if name == "F1_wording_change_neighbor":
        # 意図どおり打ったが言い換えで隣キーへ。タッチは中心寄り分布
        dx = g(0, 0.20)
        t1 = notice_delay(700); t2 = t1 + retype_delay(600)
        return [kana("A", 0, dx, g(0, 0.18), up=0), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], False
    if name == "F2_candidate_commit_then_rewrite":
        # かな→候補バーで確定(検出器に見えない)→消して隣キーで書き直し(表記変更)
        dx = g(0, 0.20)
        t_cand = int(rng.uniform(300, 900))
        t1 = t_cand + int(rng.uniform(200, 700)); t2 = t1 + retype_delay(600)
        return [kana("A", 0, dx, g(0, 0.18), up=0), other(t_cand), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], False
    if name == "F3_direction_wording_change":
        # 意図どおり上フリック→気が変わって右フリック。元フリックは斜め寄り
        ang = g(-62, 14)
        while ang > -46:
            ang = g(-62, 14)
        fx, fy = flick_vec(ang, rng.uniform(0.4, 0.7))
        rx, ry = flick_vec(g(0, 10), 0.55)
        t1 = notice_delay(700); t2 = t1 + retype_delay(600)
        return [kana("A", 0, g(0, 0.15), g(0, 0.15), fx, fy, up=0), delete(t1),
                kana("A", 0, g(0, 0.15), g(0, 0.15), rx, ry, up=t2)], False
    if name == "F4_tap_to_flick_wording":
        # 意図どおりタップ(指の流れで微小移動)→消してフリックに変更
        dist = rng.uniform(0.0, 0.24)
        fx, fy = flick_vec(g(0, 40), dist)
        rx, ry = flick_vec(g(0, 10), 0.55)
        t1 = notice_delay(700); t2 = t1 + retype_delay(600)
        return [kana("A", 0, g(0, 0.15), g(0, 0.15), fx, fy, up=0), delete(t1),
                kana("A", 0, g(0, 0.15), g(0, 0.15), rx, ry, up=t2)], False
    if name == "F5_flick_then_neighbor_tap":
        # 意図どおり元キーでフリック(開始点は境界寄り)→消して隣キータップへ言い換え
        dx = min(0.49, max(-0.2, g(0.30, 0.15)))
        fx, fy = flick_vec(g(-90, 15), rng.uniform(0.4, 0.7))
        t1 = notice_delay(700); t2 = t1 + retype_delay(600)
        return [kana("A", 0, dx, g(0, 0.18), fx, fy, up=0), delete(t1),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t2)], False
    if name == "F6_two_char_wording_change":
        dx = g(0, 0.20)
        t = 280
        t1 = t + notice_delay(800); t2 = t1 + 300; t3 = t2 + retype_delay(600)
        return [kana("A", 0, dx, g(0, 0.18), up=0),
                kana("C", 2, g(0, 0.18), g(0, 0.18), up=t),
                delete(t1), delete(t2),
                kana("B", 1, g(0, 0.18), g(0, 0.18), up=t3)], False
    if name == "F7_stale_prev_after_correction":
        # 本物の修正(A→B)の直後、Bも消し、さらに前の文字も消して隣を打つ。
        # prevKana に削除済み A が残っていると A 基準の教師が捏造される。
        dx = min(0.49, max(0.05, g(0.38, 0.10)))
        seq = [kana("A", 0, dx, g(0, 0.18), up=0), delete(400),
               kana("B", 1, g(0, 0.18), g(0, 0.18), up=800),   # ここで本物教師1
               delete(1200), delete(1500),                      # Bと、その前の文字を削除
               kana("B", 1, g(0, 0.18), g(0, 0.18), up=1900)]  # 言い換えの打ち直し
        return seq, False  # 2個目の教師が出たら誤判定
    raise ValueError(name)


SCENARIOS = [
    "T1_neighbor_miss", "T2_neighbor_miss_center_landing", "T3_direction_miss",
    "T4_weak_flick_tap", "T5_two_char_delayed_notice", "T6_slow_notice",
    "F1_wording_change_neighbor", "F2_candidate_commit_then_rewrite",
    "F3_direction_wording_change", "F4_tap_to_flick_wording",
    "F5_flick_then_neighbor_tap", "F6_two_char_wording_change",
    "F7_stale_prev_after_correction",
]


def run_detector(episodes, cfg):
    """episodes: name -> list of (gestures, is_true)。教師が出たエピソード率を返す。
    F7 は教師2個目が出たら誤判定として数える。"""
    rates = {}
    for name, eps in episodes.items():
        hit = 0
        for gestures, _ in eps:
            det = Detector(cfg)
            teachers = 0
            for gest in gestures:
                if gest.key_id is None and not cfg.candidate_reset:
                    continue  # 現行: 候補バー操作は検出器に渡らない
                if det.on_gesture(gest) is not None:
                    teachers += 1
            if name.startswith("F7"):
                hit += 1 if teachers >= 2 else 0
            else:
                hit += 1 if teachers >= 1 else 0
        rates[name] = hit / len(eps)
    return rates


def part_a():
    n = 1500 if QUICK else 4000
    rng = random.Random(SEED)
    episodes = {name: [gen_episode(name, rng) for _ in range(n)] for name in SCENARIOS}

    variants = {
        "current": DetectorCfg(),
        "strict_proj_0.25": DetectorCfg(strict_projection=True),
        "safe_v2": DetectorCfg(
            fix_stale_prev=True, candidate_reset=True,
            strict_projection=True, boundary_proj_min=0.28,
            neighbor_same_direction=True,
            dir_diff_range=(30.0, 62.0), tap_dist_range=(0.72, 1.45)),
        "safe_v2_no_caller": DetectorCfg(
            fix_stale_prev=True, candidate_reset=False,
            strict_projection=True, boundary_proj_min=0.28,
            neighbor_same_direction=True,
            dir_diff_range=(30.0, 62.0), tap_dist_range=(0.72, 1.45)),
        # 2026-12-29 実装版 (KeyCorrectionDetector.kt): safe_v2 + prev保持。
        # candidate_reset は onInterveningOperation() 配線が前提(呼出側未配線)。
        "implemented": DetectorCfg(
            prev_preserve=True, candidate_reset=True,
            strict_projection=True, boundary_proj_min=0.28,
            neighbor_same_direction=True,
            dir_diff_range=(30.0, 62.0), tap_dist_range=(0.72, 1.45)),
        "implemented_no_caller": DetectorCfg(
            prev_preserve=True, candidate_reset=False,
            strict_projection=True, boundary_proj_min=0.28,
            neighbor_same_direction=True,
            dir_diff_range=(30.0, 62.0), tap_dist_range=(0.72, 1.45)),
    }
    print("=" * 78)
    print(f"Part A: 修正検出 (n={n}/scenario, seed={SEED})")
    print("T*=本物の修正の検出率(recall) / F*=誤って教師化する率(false accept)")
    print("-" * 78)
    results = {}
    for vname, cfg in variants.items():
        results[vname] = run_detector(episodes, cfg)
    header = f"{'scenario':42s}" + "".join(f"{v:>26s}" for v in variants)
    print(header)
    for name in SCENARIOS:
        row = f"{name:42s}" + "".join(f"{results[v][name]*100:25.1f}%" for v in variants)
        print(row)

    # 仮定ミックスでの precision（真:偽の発生比を仮定。実測ではない）
    print("-" * 78)
    print("仮定ミックス precision: T1/T3/T4/T5 を真の代表、F1/F3/F4/F5 を偽の代表とし")
    print("各代表内は等重み。真:偽 = 4:1 / 1:1 / 1:4 の場合")
    true_rep = ["T1_neighbor_miss", "T3_direction_miss", "T4_weak_flick_tap",
                "T5_two_char_delayed_notice"]
    false_rep = ["F1_wording_change_neighbor", "F3_direction_wording_change",
                 "F4_tap_to_flick_wording", "F5_flick_then_neighbor_tap"]
    for vname in variants:
        tr = sum(results[vname][s] for s in true_rep) / len(true_rep)
        fr = sum(results[vname][s] for s in false_rep) / len(false_rep)
        precs = []
        for ratio in (4.0, 1.0, 0.25):
            precs.append(ratio * tr / (ratio * tr + fr) if ratio * tr + fr > 0 else 0)
        print(f"  {vname:28s} true_accept={tr*100:5.1f}% false_accept={fr*100:5.1f}% "
              f"precision(4:1/1:1/1:4)={precs[0]*100:.1f}/{precs[1]*100:.1f}/{precs[2]*100:.1f}%")

    # 誤教師1件の中心への影響 (learnFromCorrection alpha=0.15, dxNorm~-0.62)
    print("-" * 78)
    print("誤教師の毒性: 同じキーへ誤教師 dxNorm=-0.62 が k 件連続した場合の中心ずれ")
    print("  (alpha=0.15, 上限0.2, 領域モデル0と仮定)")
    center = 0.0
    for k in range(1, 8):
        center = max(-0.2, center * 0.85 + (-0.62) * 0.15)
        print(f"  k={k}: centerDx={center:+.3f} (キー寸法比)")
    print("弱い教師(実装版): alpha=0.15*weight0.4=0.06, 目標±0.30丸め, pull0.995")
    center = 0.0
    for k in range(1, 8):
        center = max(-0.2, (center * 0.94 + (-0.30) * 0.06) * 0.995)
        print(f"  k={k}: centerDx={center:+.3f} (キー寸法比)")
    return results


# ============================================================
# Part B: キー形状学習シミュレーション
# ============================================================
# 12キー想定: 3列x4行、キー間隔1。タッチ = 意図キー中心 + 個人バイアス + ガウス散布。
# 判定は AdaptiveKeyShape.decide のカプセルVoronoi移植 (tilt=0, sizeWeight可変)。
KEYS = [(c, r) for r in range(4) for c in range(3)]  # (x, y)


def decide_key(x, y, offsets, size_weights=None, margin_gate=0.0, base_key=None):
    """offsets: key->(dx,dy) 実効中心ずれ。margin_gate>0 なら STEALTH の
    『margin < winnerWidth*0.05 なら替えない』を再現 (width=1)。"""
    best = second = 1e18
    winner = None
    for k in KEYS:
        ox, oy = offsets.get(k, (0.0, 0.0))
        cx, cy = k[0] + ox, k[1] + oy
        # 水平カプセル線分 (half=0.25) への距離
        px = cx - 0.25 if x < cx - 0.25 else (cx + 0.25 if x > cx + 0.25 else x)
        d = math.hypot(x - px, y - cy)
        if size_weights:
            d /= size_weights.get(k, 1.0)
        if d < best:
            second, best, winner = best, d, k
        elif d < second:
            second = d
    if margin_gate > 0 and base_key is not None and winner != base_key:
        if second - best < margin_gate:
            return base_key
    return winner


def base_key_of(x, y):
    """適応なし判定 = 矩形境界(最近傍中心)。"""
    return min(KEYS, key=lambda k: (x - k[0]) ** 2 + (y - k[1]) ** 2)


def clamp(v, lim):
    return max(-lim, min(lim, v))


def gen_touches(bias, sigma, n, rng, per_key_bias=None):
    out = []
    for _ in range(n):
        intended = KEYS[rng.randrange(len(KEYS))]
        bx, by = bias
        if per_key_bias:
            pbx, pby = per_key_bias[intended]
            bx, by = bx + pbx, by + pby
        out.append((intended, intended[0] + bx + rng.gauss(0, sigma),
                    intended[1] + by + rng.gauss(0, sigma)))
    return out


def eval_key_error(samples, offsets, margin_gate=0.0, size_weights=None):
    err = 0
    for intended, x, y in samples:
        base = base_key_of(x, y) if margin_gate > 0 else None
        if decide_key(x, y, offsets, size_weights, margin_gate, base) != intended:
            err += 1
    return err / len(samples)


def part_b_keys():
    n = 15000 if QUICK else 40000
    print("=" * 78)
    print(f"Part B1: キー誤判定率 (3x4格子, n={n}/条件)")
    print("バイアス=全キー共通の中心ずれ。学習=中心オフセットをバイアスへ寄せる")
    print("-" * 78)
    for sigma in (0.18, 0.25):
        for bias in [(0.0, 0.0), (0.12, 0.05), (0.20, 0.10), (0.30, 0.15)]:
            rng = random.Random(SEED + 1)
            samples = gen_touches(bias, sigma, n, rng)
            no_adapt = eval_key_error(samples, {})
            # キャリブレーション推定: キーあたり8試行、縮小 n/(n+6)、残差上限0.18
            # (領域モデルが共通分を吸う理想化として実効上限0.22でクランプ)
            est_rng = random.Random(SEED + 5)
            est = {k: (clamp((bias[0] + est_rng.gauss(0, sigma / math.sqrt(8))) * 8 / 14, 0.22),
                       clamp((bias[1] + est_rng.gauss(0, sigma / math.sqrt(8))) * 8 / 14, 0.22))
                   for k in KEYS}
            calib = eval_key_error(samples, est)
            oracle = {k: (clamp(bias[0], 0.22), clamp(bias[1], 0.22)) for k in KEYS}
            ora = eval_key_error(samples, oracle)
            ora_gate = eval_key_error(samples, oracle, margin_gate=0.05)
            print(f"sigma={sigma:.2f} bias=({bias[0]:+.2f},{bias[1]:+.2f}) "
                  f"適応なし={no_adapt*100:5.2f}% キャリブ推定(8試行/キー)={calib*100:5.2f}% "
                  f"上限内オラクル={ora*100:5.2f}% オラクル+marginゲート0.05={ora_gate*100:5.2f}%")

    # キー別バイアス (共通分なし、キーごとに sd=0.08)
    print("-" * 78)
    rng = random.Random(SEED + 2)
    per_key = {k: (rng.gauss(0, 0.08), rng.gauss(0, 0.08)) for k in KEYS}
    for sigma in (0.18, 0.25):
        r = random.Random(SEED + 3)
        samples = gen_touches((0, 0), sigma, n, r, per_key_bias=per_key)
        no_adapt = eval_key_error(samples, {})
        est_rng = random.Random(SEED + 6)
        est8 = {k: (clamp((per_key[k][0] + est_rng.gauss(0, sigma / math.sqrt(8))) * 8 / 14, 0.18),
                    clamp((per_key[k][1] + est_rng.gauss(0, sigma / math.sqrt(8))) * 8 / 14, 0.18))
                for k in KEYS}
        calib = eval_key_error(samples, est8)
        oracle = {k: (clamp(per_key[k][0], 0.22), clamp(per_key[k][1], 0.22)) for k in KEYS}
        ora = eval_key_error(samples, oracle)
        print(f"キー別バイアスsd=0.08 sigma={sigma:.2f} 適応なし={no_adapt*100:5.2f}% "
              f"キャリブ推定={calib*100:5.2f}% オラクル={ora*100:5.2f}%")

    # sizeWeight の単独効果: 全キー一律に大きくしても相対判定は変わらないことの確認
    print("-" * 78)
    rng = random.Random(SEED + 4)
    bias, sigma = (0.15, 0.05), 0.20
    samples = gen_touches(bias, sigma, n, rng)
    base = eval_key_error(samples, {})
    all_big = eval_key_error(samples, {}, size_weights={k: 1.20 for k in KEYS})
    print(f"sizeWeight全キー1.20: 適応なし={base*100:.2f}% -> {all_big*100:.2f}% "
          f"(一律拡大は相対判定を変えない)")


def part_b_stream():
    """日常学習(自己確認)・修正教師だけのストリーム学習。"""
    print("=" * 78)
    print("Part B2: ストリーム学習 (共通バイアス(+0.18,+0.08), sigma=0.20, 30000打鍵)")
    print("日常学習=判定キーへのEMA alpha0.03(上限0.2,prior pull0.995)")
    print("修正教師=誤キーに気づいて直す確率0.8、検出器を通ったものだけ alpha0.15")
    print("反映は500打鍵ごとのセッション境界(pending)。評価は学習後の独立20000打鍵")
    print("-" * 78)
    bias, sigma = (0.18, 0.08), 0.20
    for mode in ("none", "online_only", "correction_only", "online+correction",
                 "correction_only_false_teachers", "correction_capped_target",
                 "online+correction_capped"):
        rng = random.Random(SEED + 10)
        shapes = {k: [0.0, 0.0] for k in KEYS}       # 反映済み
        pending = {k: [0.0, 0.0] for k in KEYS}
        det = Detector()
        clock = 0
        teachers = 0
        for i in range(30000):
            intended = KEYS[rng.randrange(len(KEYS))]
            x = intended[0] + bias[0] + rng.gauss(0, sigma)
            y = intended[1] + bias[1] + rng.gauss(0, sigma)
            offsets = {k: tuple(v) for k, v in shapes.items()}
            base = base_key_of(x, y)
            got = decide_key(x, y, offsets, margin_gate=0.05, base_key=base)
            clock += 300
            # 日常学習: 判定キーの中心基準のタッチずれ (evidenceUp と同じ)
            if "online" in mode:
                p = pending[got]
                dxn, dyn = x - got[0], y - got[1]
                if math.hypot(dxn, dyn) <= 0.6:
                    p[0] = clamp((p[0] * 0.97 + dxn * 0.03) * 0.995, 0.2)
                    p[1] = clamp((p[1] * 0.97 + dyn * 0.03) * 0.995, 0.2)
            # 修正: 誤キーなら気づいて消して打ち直す (検出器経由)
            if "correction" in mode:
                g1 = Gesture(str(got), True, False, got[0], got[1], x, y, 0, 0, 80, clock)
                det.on_gesture(g1)
                if got != intended and rng.random() < 0.8:
                    clock += 500
                    det.on_gesture(delete(clock))
                    clock += 450
                    rx = intended[0] + bias[0] + rng.gauss(0, sigma)
                    ry = intended[1] + bias[1] + rng.gauss(0, sigma)
                    t = det.on_gesture(Gesture(str(intended), True, False,
                                               intended[0], intended[1], rx, ry,
                                               0, 0, 80, clock))
                    if t is not None:
                        teachers += 1
                        key = intended
                        dist = math.hypot(t["dx"], t["dy"])
                        scale = 0.6 / dist if dist > 0.6 else 1.0
                        p = pending[key]
                        if "capped" in mode:
                            # 教師目標を±0.25に丸め alpha 0.05 (裾サンプルへの過剰追随防止案)
                            tx_ = clamp(t["dx"] * scale, 0.25)
                            ty_ = clamp(t["dy"] * scale, 0.25)
                            p[0] = clamp(p[0] * 0.95 + tx_ * 0.05, 0.2)
                            p[1] = clamp(p[1] * 0.95 + ty_ * 0.05, 0.2)
                        else:
                            p[0] = clamp(p[0] * 0.85 + t["dx"] * scale * 0.15, 0.2)
                            p[1] = clamp(p[1] * 0.85 + t["dy"] * scale * 0.15, 0.2)
                elif mode == "correction_only_false_teachers" and rng.random() < 0.01:
                    # 言い換え削除→隣キー (誤教師の混入 1%/打鍵)
                    clock += 600
                    det.on_gesture(delete(clock))
                    clock += 500
                    nb = (min(2, got[0] + 1), got[1])
                    if nb != got:
                        t = det.on_gesture(Gesture(str(nb), True, False, nb[0], nb[1],
                                                   nb[0] + rng.gauss(0, sigma),
                                                   nb[1] + rng.gauss(0, sigma),
                                                   0, 0, 80, clock))
                        if t is not None:
                            teachers += 1
                            p = pending[nb]
                            dist = math.hypot(t["dx"], t["dy"])
                            scale = 0.6 / dist if dist > 0.6 else 1.0
                            p[0] = clamp(p[0] * 0.85 + t["dx"] * scale * 0.15, 0.2)
                            p[1] = clamp(p[1] * 0.85 + t["dy"] * scale * 0.15, 0.2)
            if (i + 1) % 500 == 0:
                shapes = {k: list(v) for k, v in pending.items()}
        offsets = {k: tuple(v) for k, v in shapes.items()}
        mean_off = (sum(v[0] for v in shapes.values()) / len(KEYS),
                    sum(v[1] for v in shapes.values()) / len(KEYS))
        rng_eval = random.Random(SEED + 99)
        err = eval_key_error(gen_touches(bias, sigma, 20000, rng_eval), offsets, margin_gate=0.05)
        print(f"{mode:36s} 学習後誤キー率={err*100:5.2f}% "
              f"平均中心ずれ=({mean_off[0]:+.3f},{mean_off[1]:+.3f}) 教師数={teachers}")


def part_b_direction():
    print("=" * 78)
    print("Part B3: フリック方向誤判定率")
    print("角度=意図方向+個人回転バイアスdelta+ガウス散布sd。学習オフセット上限12°")
    print("4方向(境界45°)と8スロットTfbi(中心0/35/90..、斜めセクター幅45°)")
    print("-" * 78)
    centers4 = [0, 90, 180, -90]
    centers8 = [0, 35, 90, 125, 180, -125, -90, -35]

    def err_rate(delta, sd, offset, centers, n, rng):
        err = 0
        for _ in range(n):
            intended = centers[rng.randrange(len(centers))]
            ang = intended + delta + rng.gauss(0, sd)
            # 学習済み中心 = 基本角+offset の最近傍
            def angdiff(a, b):
                d = abs(a - b) % 360
                return min(d, 360 - d)
            got = min(centers, key=lambda c: angdiff(ang, c + offset))
            if got != intended:
                err += 1
        return err / n

    n = 20000 if QUICK else 40000
    for sd in (12, 18):
        for delta in (0, 10, 18, 25, 35):
            rng = random.Random(SEED + 20)
            e4_none = err_rate(delta, sd, 0, centers4, n, rng)
            e4_cap = err_rate(delta, sd, clamp(delta, 12), centers4, n, rng)
            e4_ora = err_rate(delta, sd, delta, centers4, n, rng)
            e8_none = err_rate(delta, sd, 0, centers8, n, rng)
            e8_cap = err_rate(delta, sd, clamp(delta, 12), centers8, n, rng)
            e8_ora = err_rate(delta, sd, delta, centers8, n, rng)
            print(f"sd={sd:2d}° delta={delta:2d}° | 4方向: なし={e4_none*100:5.2f}% "
                  f"上限12°={e4_cap*100:5.2f}% 無制限={e4_ora*100:5.2f}% | "
                  f"8スロット: なし={e8_none*100:5.2f}% 上限12°={e8_cap*100:5.2f}% "
                  f"無制限={e8_ora*100:5.2f}%")

    # 2段階フリック: 1段目と2段目でバイアスが違う場合、段階別学習の価値
    print("-" * 78)
    print("2段階フリック (sd=14°, 1段目delta=+15°, 2段目delta=-10°、4方向判定)")
    rng = random.Random(SEED + 21)
    for label, off1, off2 in (("学習なし", 0, 0),
                              ("共通オフセットのみ(+2.5°平均)", 2.5, 2.5),
                              ("段階別(上限12°)", 12, -10),
                              ("段階別無制限", 15, -10)):
        e1 = err_rate(15, 14, off1, centers4, n, rng)
        e2 = err_rate(-10, 14, off2, centers4, n, rng)
        both = 1 - (1 - e1) * (1 - e2)
        print(f"  {label:28s} 1段目={e1*100:5.2f}% 2段目={e2*100:5.2f}% "
              f"どちらか誤り={both*100:5.2f}%")

    # 方向学習の到達速度: EMA weight階層 (stage0.35w cap6 / type0.5w cap8 / key1.0w cap12)
    print("-" * 78)
    print("方向オフセット学習の到達 (delta=18°, sd=14°, 教師weight: 日常0.03/修正0.2/キャリブ0.35)")
    print("同一キー・同方向の教師が k 件来た時点の総オフセット(上限12°)と残差")
    for delta_true in (6, 18):
      for w, label in ((0.03, "日常"), (0.2, "修正教師"), (0.35, "キャリブ")):
        # 200軌跡の平均とsd (単一軌跡はEMA分散が大きくて読めない)
        mark_ks = (5, 10, 20, 50, 100, 200)
        totals = {k: [] for k in mark_ks}
        for trial in range(200):
            rng = random.Random(SEED + 22 + trial)
            stage = typ = key = 0.0
            for k in range(1, 201):
                diff = delta_true + rng.gauss(0, 14)
                if abs(diff) <= 30:  # guardRejectedAngle
                    stage = clamp(stage * (1 - w * 0.35) + diff * w * 0.35, 6)
                    typ = clamp(typ * (1 - w * 0.5) + diff * w * 0.5, 8)
                    key = clamp(key * (1 - w) + diff * w, 12)
                if k in totals:
                    totals[k].append(clamp(stage + typ + key, 12))
        def mean_sd(v):
            m = sum(v) / len(v)
            return m, math.sqrt(sum((t - m) ** 2 for t in v) / len(v))
        print(f"  delta={delta_true}° {label:10s} w={w}: " +
              " ".join(f"k={k}:{mean_sd(totals[k])[0]:.1f}±{mean_sd(totals[k])[1]:.1f}°"
                       for k in mark_ks))


def part_b_visual():
    print("=" * 78)
    print("Part B4: 見た目変形の大きさ見積り")
    print("キー幅14mm・高さ13mmと仮定 (71mm幅端末/5列相当)。判定境界の移動量:")
    print("  共通バイアス学習(全キー同量) -> 境界はオフセット分まるごと移動")
    print("  個別キー残差のみ -> 隣との境界はオフセットの約半分だけ移動")
    print("-" * 78)
    for off in (0.03, 0.05, 0.10, 0.15, 0.22):
        print(f"  centerDx={off:.2f}: 共通なら境界移動={off*14:.2f}mm / "
              f"個別残差なら={off*14/2:.2f}mm")
    print("ポップアップセル中心ずれ popupDirectionShift (セル12mmと仮定):")
    for deg in (3, 5, 8, 12):
        shift = 2 * math.sin(math.radians(deg) / 2)  # セル単位のずれ大きさ
        print(f"  方向オフセット{deg:2d}°: ずれ={shift:.3f}セル = {shift*12:.2f}mm")
    print("-" * 78)
    print("視覚フィードバック閉ループ: ユーザーが変形後の見た目中心を狙うと")
    print("狙点が元中心から見た目中心へ追随率分だけ移り、タッチ=狙点+モーターバイアス。")
    print("平衡点 offset = bias/(1-追随率) (追随率1では平衡なし=上限まで漂う)。")
    print("学習がタッチ平均へ中心を寄せ続けると平衡点は:")
    for follow in (0.0, 0.5, 0.8, 1.0):
        # 平衡: offset = offset + bias*(1-follow) - ... を反復で解く
        # touch_mean_rel = (visual_center -判定中心) + bias*(1-follow)
        # visual_center =判定中心+offset なので学習目標 = offset + bias*(1-follow)
        # -> follow<1 では上限まで暴走方向、follow=1 では任意点で安定(学習信号消失)
        bias = 0.15
        off = 0.0
        for _ in range(200):
            # 狙点 = (1-follow)*元中心 + follow*見た目中心(=判定中心+off)
            # タッチ平均 = 狙点 + bias。学習はタッチ平均へ中心を寄せる。
            target = follow * off + bias
            off = clamp(off * 0.97 + target * 0.03, 0.22)
        print(f"  追随率={follow:.1f}: 200回更新後のoffset={off:+.3f} "
              f"(真のバイアス0.15)")
    print("実装版の減衰 (alpha x0.25=0.0075, prior pull 0.99, 2000回更新):")
    for follow in (0.0, 0.5, 0.8, 1.0):
        off = 0.0
        for _ in range(2000):
            target = follow * off + 0.15
            off = clamp((off * (1 - 0.0075) + target * 0.0075) * 0.99, 0.22)
        print(f"  追随率={follow:.1f}: 平衡offset={off:+.3f} (真のバイアス0.15)")


def part_c_direction_residual():
    """方向3階層: 旧合算 vs 残差学習(実装版)。各階層EMA重み stage0.35w/type0.5w/key1.0w,
    cap 6/8/12、総量上限12、|diff|>30棄却。diffはクランプしない
    (先に丸めるとEMA到達点が0側へ偏る)。"""
    print("=" * 78)
    print("Part C: 方向階層 旧合算 vs 残差学習 (sd=14°, 200軌跡平均±sd)")

    def run(true_diffs, w, n, residual, trials=200):
        finals = []
        for t in range(trials):
            rng = random.Random(1000 + t)
            stage = typ = 0.0
            keys = [0.0] * len(true_diffs)
            for i in range(n):
                k = i % len(true_diffs)
                diff = true_diffs[k] + rng.gauss(0, 14)
                if abs(diff) > 30:
                    continue
                if residual:
                    stage = clamp(stage * (1 - w * 0.35)
                                  + (diff - typ - keys[k]) * w * 0.35, 6)
                    typ = clamp(typ * (1 - w * 0.5)
                                + (diff - stage - keys[k]) * w * 0.5, 8)
                    keys[k] = clamp(keys[k] * (1 - w)
                                    + (diff - stage - typ) * w, 12)
                else:
                    stage = clamp(stage * (1 - w * 0.35) + diff * w * 0.35, 6)
                    typ = clamp(typ * (1 - w * 0.5) + diff * w * 0.5, 8)
                    keys[k] = clamp(keys[k] * (1 - w) + diff * w, 12)
            finals.append([clamp(stage + typ + keys[k], 12)
                           for k in range(len(true_diffs))])
        out = []
        for k in range(len(true_diffs)):
            m = sum(f[k] for f in finals) / trials
            sd = math.sqrt(sum((f[k] - m) ** 2 for f in finals) / trials)
            out.append(f"key{k}:{m:+.2f}±{sd:.2f}")
        return " ".join(out)

    for label, diffs, w, n in (
            ("共通6° キャリブw0.35 n40", [6], 0.35, 40),
            ("共通6° 日常w0.03 n200", [6], 0.03, 200),
            ("共通18° キャリブ n40", [18], 0.35, 40),
            ("キー別 A10/B0 キャリブ n80", [10, 0], 0.35, 80),
            ("キー別 A10/B-6 日常 n400", [10, -6], 0.03, 400),
            ("共通0°(ノイズのみ) キャリブ n40", [0], 0.35, 40)):
        print(f"  {label:32s} 旧合算 {run(diffs, w, n, False)}")
        print(f"  {'':32s} 残差   {run(diffs, w, n, True)}")


if __name__ == "__main__":
    part_a()
    part_b_keys()
    part_b_stream()
    part_b_direction()
    part_b_visual()
    part_c_direction_residual()
