#!/usr/bin/env python3
"""話者分離強化＋相手表記同調の統合影評価（2026-12-29、影評価のみ）。

既定挙動は変えない。Android本番コードは編集しない。報告用80対は使わない。
端末ログ原文は使わない。調整用最小対126対（主指標252件）＋notation別枠12件と、
その screen/notation 文から合成した画面ノード列だけを使う。

問い:
  1) 画面構造（左右・吹き出し容器・時刻/既読・名前/アバター・UIノイズ・
     viewId・引用ブロック）から「相手文だけ」をどれだけ安全に抽出できるか。
     現行判定（StructuredScreenContext の移植）と提案判定を比べる。
  2) 確信度が低いとき文脈なしへ落とすゲート（2段: 表記同調は強確信のみ、
     S9文脈は弱確信まで可、以下は文脈なし）の損益分岐はどこか。
     誤帰属率・混在率が何%を超えると文脈なしより悪くなるか。
  3) 相手表記同調（記録タイリング緩和込み）は抽出の汚染にどれだけ弱いか。

注意:
  - 合成画面のアーキタイプ等重みは実頻度ではない。抽出器の穴の所在と、
    下流（S9/表記）への伝播の形を見るための条件である。
  - 自分の文＝対の相手側 screen（競合支持文）は敵対的合成。実画面で自分の文が
    常に競合を支持するわけではない（中立な自分の文はほぼ無害と既測）。
    ここでの誤帰属の害は上限側の見積もり。
  - S9出力は既存キャッシュ（context_notation_shadow と同じ条件）の再利用で、
    新規推論はしない。

実行: PYTHONDONTWRITEBYTECODE=1 python3 tools/eval_hark/overnight_context_shadow.py
"""
import collections
import random
import re
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from context_notation_shadow import (  # noqa: E402
    NotationSets, UI, apply_notation_param, exact_ok, is_all_kana, load_mp,
    load_s9_out)
from s9_verify import TOOLS, load_pool  # noqa: E402

W, H = 1000, 2000  # 合成画面の座標系（比率だけが意味を持つ）


# ================= 1) ノードモデルと話者判定 =================
class Node:
    __slots__ = ('text', 'truth', 'left', 'top', 'right', 'bottom', 'view_id',
                 'clickable', 'heading', 'editable', 'from_desc', 'depth',
                 'c_left', 'c_right', 'c_view_id', 'order')

    def __init__(self, text, truth, box=None, view_id='', clickable=False,
                 heading=False, editable=False, from_desc=False, depth=2,
                 container=None, c_view_id=''):
        self.text, self.truth = text, truth
        self.left, self.top, self.right, self.bottom = box or (-1, -1, -1, -1)
        self.view_id, self.clickable = view_id, clickable
        self.heading, self.editable = heading, editable
        self.from_desc, self.depth = from_desc, depth
        self.c_left, self.c_right = (container[0], container[2]) if container \
            else (-1, -1)
        self.c_view_id = c_view_id
        self.order = 0

    @property
    def cx(self):
        return (self.left + self.right) / 2 if self.right > self.left else -1


UI_WORDS = {'コピー', '共有', '送信', '検索', 'ホーム', '戻る', '閉じる',
            'メニュー', '設定', '既読', '未読', '返信', 'いいね', '再生成',
            '音声通話を開始', 'その他のオプション', 'フィード', 'アイデア',
            '目標', '通知', 'プロフィール', '翻訳', '転送'}
TIME_RE = re.compile(r'^\d{1,2}:\d{2}$')
DATE_RE = re.compile(r'^(\d{4}年)?\d{1,2}月\d{1,2}日')
READ_WORDS = {'既読', '未読', '送信済み', '配信済み', '既読済み'}
SELF_ID = {'self', 'me', 'mine', 'outgoing', 'sent', 'own', 'user', 'sender'}
PARTNER_ID = {'partner', 'other', 'incoming', 'received', 'assistant', 'bot',
              'opponent', 'receiver', 'ai'}
QUOTE_ID = {'quote', 'quoted', 'reply', 'replied', 'citation'}


def id_tokens(view_id):
    if not view_id:
        return set()
    tail = view_id.rsplit('/', 1)[-1]
    toks = re.split(r'[^A-Za-z]+', tail)
    out = set()
    for t in toks:
        out.update(x.lower() for x in
                   re.split(r'(?<=[a-z])(?=[A-Z])', t) if x)
    return out


def view_id_side(n):
    for vid in (n.view_id, n.c_view_id):
        toks = id_tokens(vid)
        s, p = bool(toks & SELF_ID), bool(toks & PARTNER_ID)
        if s ^ p:
            return 'self' if s else 'partner'
    return None


def geometry(n):
    """文字ノードと吹き出し容器のうち狭い方（現行 geometry() の移植）。"""
    def of(l, r):
        return (l / W, r / W) if r > l else None
    own, cont = of(n.left, n.right), of(n.c_left, n.c_right)
    if own is None:
        return cont
    if cont is None:
        return own
    return cont if (cont[1] - cont[0]) < (own[1] - own[0]) - 0.05 else own


def edge_side(n):
    """現行 edgeSide() の移植。戻り値 (side, conf) or None。"""
    g = geometry(n)
    if g is None:
        return None
    l, r = g
    width, center = r - l, (l + r) / 2
    if width >= 0.92:
        return None
    if l <= 0.20 and r <= 0.85 and center < 0.50:
        return 'partner', min(0.95, max(0.65, 0.95 - l))
    if r >= 0.80 and l >= 0.15 and center > 0.50:
        return 'self', min(0.95, max(0.65, 0.95 - (1.0 - r)))
    if center < 0.40:
        return 'partner', 0.60
    if center > 0.60:
        return 'self', 0.60
    return None


def kind_of(n):
    """ScreenNodeFilter.kindOf の近似移植（UI/BODY/LABEL）。"""
    t = n.text.strip()
    if not t or not re.search(r'[ぁ-ゖァ-ヺ一-鿿々]', t):
        return 'UI'
    if t in UI_WORDS:
        return 'UI'
    if n.clickable and len(t) <= 12 and not re.search(r'[。、！？!?「」]', t):
        hira = len(re.findall(r'[ぁ-ゖ]', t)) >= 4
        if not re.search(r'[一-鿿々]', t) and not hira:
            return 'UI'
        if n.from_desc and not hira:
            return 'UI'
        return 'LABEL'
    if n.heading or len(t) >= 12 or re.search(r'[。、！？!?「」]', t) or \
            (len(t) >= 6 and re.search(r'[ぁ-ゖ]', t)):
        return 'BODY'
    return 'LABEL'


def name_of_desc(t):
    for suf in ('さんのプロフィール画像', 'のプロフィール画像', 'のプロフィール',
                'のアイコン', 'のアバター'):
        if len(t) > len(suf) and t.endswith(suf):
            return t[:-len(suf)]
    return None


def classify_current(nodes, editor_present):
    """現行 StructuredScreenContext.analyze の話者判定部分の移植。

    戻り値 {id(node): (side, conf, reason)}。UIノードは落とす（時刻・既読も
    ここで消える＝現行は時刻/既読信号を使えない）。
    """
    cands = []
    for n in nodes:
        name = name_of_desc(n.text.strip())
        kind = 'LABEL' if name else kind_of(n)
        if kind == 'UI' and not n.editable:
            continue
        role = 'EDITOR' if n.editable else 'HEADING' if n.heading else \
            'MESSAGE' if kind == 'BODY' else 'LABEL'
        cands.append((n, role))
    # 同文重複は位置の良い方を残す（現行 dedupe）
    best = {}
    for n, role in cands:
        g = geometry(n)
        score = (1 - (g[1] - g[0])) if g else 0.0
        key = n.text if role != 'EDITOR' else f'\0{n.order}'
        if key not in best or score > best[key][0]:
            best[key] = (score, n, role)
    cands = [(n, role) for _, n, role in
             sorted(best.values(), key=lambda x: x[1].order)]
    self_bubbles = sum(1 for n, role in cands
                       if role in ('MESSAGE', 'LABEL')
                       and (edge_side(n) or (None,))[0] == 'self')
    vid_sides = sum(1 for n, _ in cands if view_id_side(n))
    msg = sum(1 for _, role in cands if role == 'MESSAGE')
    chat = self_bubbles > 0 or vid_sides > 0 or (editor_present and msg >= 3)
    out = {}
    for n, role in cands:
        if role not in ('MESSAGE', 'LABEL', 'HEADING'):
            out[id(n)] = ('unknown', 0.0, 'none')
            continue
        vs = view_id_side(n)
        if vs:
            out[id(n)] = (vs, 0.90, 'view_id')
            continue
        es = edge_side(n)
        if es:
            out[id(n)] = (es[0], es[1], 'edge')
            continue
        g = geometry(n)
        if chat and role == 'MESSAGE' and g and g[0] <= 0.12 \
                and (g[1] - g[0]) >= 0.80:
            out[id(n)] = ('partner', 0.55, 'full_width')
            continue
        out[id(n)] = ('unknown', 0.0, 'none')
    return out


def is_meta(n):
    t = n.text.strip()
    if TIME_RE.match(t):
        return 'time'
    if t in READ_WORDS or re.match(r'^既読\s*\d+$', t):
        return 'read'
    if DATE_RE.match(t) and len(t) <= 12:
        return 'date'
    return None


def classify_proposed(nodes, editor_present, use_meta=True, use_name=True,
                      conflict_demote=True, quote_exclude=True,
                      fullwidth_guard=True):
    """提案判定: 証拠の投票＋競合降格＋引用除外＋画面ゲート。

    現行との差分:
      - 時刻/既読ノードを UI として捨てず META として保持し、隣接で投票する
        （既読が吹き出しの左＝自分の文、時刻が右＝相手の文、時刻が左＝自分）。
        ※現行 ScreenNodeFilter は時刻（日本語なし）・既読（UI語）を落とすため
          この信号は現在失われている。保持が前提条件。
      - 名前ラベル/アバター説明が吹き出しの上・左にあれば相手へ投票。
      - viewId と辺が食い違えば viewId を無条件に勝たせず unknown へ降格。
      - 引用ブロック（容器 id に quote/reply 系、または吹き出し容器の内側に
        入れ子になった容器）は吹き出し主の発話として数えない。
        ※現行 Node は「最も近いクリック可能祖先」しか持たず、引用の入れ子は
          表現できない。祖先チェーン（少なくとも2段）の追加が前提条件。
      - 全幅本文は「自分吹き出し or viewId 側」の強いチャット証拠があるとき
        だけ弱い相手投票。入力欄＋本文3件だけでは相手にしない
        （全幅の自分文まで相手に誤帰属する形を塞ぐ）。
    戻り値 ({id(node): (side, conf, reasons)}, gate_tier, gate_info)
      gate_tier: 'strong'（表記同調可）/ 'weak'（S9文脈のみ）/ 'fallback'
    """
    metas, bodies, labels = [], [], []
    for n in nodes:
        if n.editable:
            continue
        m = is_meta(n)
        if m:
            metas.append((n, m))
            continue
        name = name_of_desc(n.text.strip())
        if name:
            labels.append((n, 'avatar'))
            continue
        kind = kind_of(n)
        if kind == 'UI':
            continue
        # 短い吹き出し（すごいね/めっちゃわらった）は LABEL に落ちるため
        # LABEL も側判定の対象にする（現行と同じ）。名前投票の源は
        # 「短く・句読点なし・クリック不可」のラベルだけに限る
        # （短い本文ラベルが下の段落へ相手投票する誤爆を防ぐ）。
        bodies.append(n)
        if kind == 'LABEL' and not n.clickable and len(n.text.strip()) <= 16 \
                and not re.search(r'[。、！？!?]', n.text) \
                and 0 < n.right - n.left <= 0.40 * W:
            labels.append((n, 'label'))

    # 画面全体の証拠（強いものだけ数える）
    self_edge = sum(1 for n in bodies
                    if (edge_side(n) or (None,))[0] == 'self')
    vid_sides = sum(1 for n in bodies if view_id_side(n))
    strong_chat = self_edge > 0 or vid_sides > 0
    weak_chat = strong_chat or editor_present

    def meta_votes(n):
        """隣接する時刻/既読からの投票 [(side, weight, why)]。"""
        votes = []
        if n.right <= n.left:
            return votes
        for m, mkind in metas:
            if mkind == 'date' or m.right <= m.left:
                continue
            # 縦に重なる（吹き出しの下端付近の時刻も拾うため少し緩める）
            if m.top > n.bottom + 40 or m.bottom < n.top - 40:
                continue
            if m.right <= n.left + 10:      # メタが吹き出しの左
                if mkind == 'read':
                    votes.append(('self', 3.0, 'read_left'))
                else:
                    votes.append(('self', 1.5, 'time_left'))
            elif m.left >= n.right - 10:    # メタが吹き出しの右
                if mkind == 'time':
                    votes.append(('partner', 1.5, 'time_right'))
                # 既読が右にある形は通常ないので投票しない
        return votes

    def name_votes(n):
        votes = []
        if n.right <= n.left:
            return votes
        for lab, lkind in labels:
            if lab.right <= lab.left:
                continue
            above = lab.bottom <= n.top + 10 and n.top - lab.bottom <= 90
            left_aligned = abs(lab.left - n.left) <= 140 or lab.right <= n.left
            same_row_left = lab.right <= n.left + 10 and \
                lab.top < n.bottom and lab.bottom > n.top
            if (above and left_aligned) or same_row_left:
                votes.append(('partner', 2.0, f'{lkind}_adjacent'))
                break
        return votes

    out, conflicts = {}, 0
    for n in bodies:
        if quote_exclude and (id_tokens(n.c_view_id) & QUOTE_ID or
                              id_tokens(n.view_id) & QUOTE_ID):
            out[id(n)] = ('unknown', 0.0, 'quote_excluded')
            continue
        votes = []
        vs = view_id_side(n)
        if vs:
            votes.append((vs, 3.0, 'view_id'))
        es = edge_side(n)
        if es:
            # 辺の強さ: 強辺=3、中心寄り弱辺(conf0.60)=0.8
            votes.append((es[0], 3.0 if es[1] >= 0.65 else 0.8, 'edge'))
        if use_meta:
            votes += meta_votes(n)
        if use_name:
            votes += name_votes(n)
        g = geometry(n)
        if g and g[0] <= 0.12 and (g[1] - g[0]) >= 0.80 and not es and not vs:
            if strong_chat or not fullwidth_guard and weak_chat:
                votes.append(('partner', 0.7, 'full_width'))
        score = collections.Counter()
        for side, w, _ in votes:
            score[side] += w
        p, s = score['partner'], score['self']
        reasons = '+'.join(sorted({why for _, _, why in votes})) or 'none'
        if p == 0 and s == 0:
            out[id(n)] = ('unknown', 0.0, reasons)
            continue
        if conflict_demote and min(p, s) >= 2.0 and \
                max(p, s) < 2.0 * min(p, s):
            conflicts += 1
            out[id(n)] = ('unknown', 0.3, reasons + '|conflict')
            continue
        side = 'partner' if p > s else 'self'
        margin = abs(p - s)
        conf = 0.5 + 0.45 * margin / (margin + 2.0)
        out[id(n)] = (side, round(conf, 3), reasons)

    label_only = {id(n) for n, _ in labels}
    partner = [(n, out[id(n)][1]) for n in bodies
               if out.get(id(n), ('',))[0] == 'partner'
               and id(n) not in label_only]
    partner_strong = [n for n, c in partner if c >= 0.65]
    self_known = sum(1 for n in bodies
                     if out.get(id(n), ('',))[0] == 'self')
    unknown_body = sum(1 for n in bodies
                       if out.get(id(n), ('',))[0] == 'unknown')
    # ゲート: 表記同調（表記をそのまま写す強い用途）は強確信＋画面証拠必須。
    # S9文脈は弱確信まで許すが、競合が多い画面・証拠のない画面は文脈なしへ。
    evidence = strong_chat or bool(metas) or bool(labels) or editor_present
    if partner_strong and evidence and conflicts == 0:
        tier = 'strong'
    elif partner and weak_chat and conflicts == 0:
        tier = 'weak'
    else:
        tier = 'fallback'
    info = dict(partner=len(partner), partner_strong=len(partner_strong),
                self_known=self_known, unknown_body=unknown_body,
                conflicts=conflicts, strong_chat=strong_chat,
                metas=len(metas), labels=len(labels))
    return out, tier, info


# ================= 2) 合成画面アーキタイプ =================
def ui_header():
    return [Node('戻る', 'ui', (0, 0, 90, 90), clickable=True),
            Node('音声通話を開始', 'ui', (820, 0, 910, 90), clickable=True),
            Node('その他のオプション', 'ui', (920, 0, 1000, 90),
                 clickable=True)]


def editor():
    return [Node('', 'editor', (60, 1820, 840, 1940), editable=True),
            Node('送信', 'ui', (860, 1840, 980, 1930), clickable=True)]


def archetypes(partner_text, own_text):
    """{名前: (nodes, editor_present)}。truth は partner/self/ui/meta/doc/
    quote_self/editor。座標は比率だけが意味を持つ合成値。"""
    P, O = partner_text, own_text
    arch = {}
    # LINE型: 左=相手（時刻は右）、右=自分（既読+時刻は左）
    arch['line_bubble'] = (ui_header() + [
        Node(P, 'partner', (120, 300, 620, 390), clickable=True),
        Node('12:30', 'meta', (630, 345, 705, 385)),
        Node(O, 'self', (380, 460, 880, 550), clickable=True),
        Node('既読', 'meta', (300, 465, 365, 505)),
        Node('12:31', 'meta', (290, 510, 370, 545)),
    ] + editor(), True)
    # グループ: アバター+名前が相手吹き出しの上
    arch['group_name_avatar'] = (ui_header() + [
        Node('相手のプロフィール画像', 'meta', (20, 280, 105, 365),
             from_desc=True),
        Node('相手の名前', 'meta', (120, 258, 330, 300)),
        Node(P, 'partner', (120, 310, 620, 400), clickable=True),
        Node('12:30', 'meta', (630, 355, 705, 395)),
        Node(O, 'self', (380, 470, 880, 560), clickable=True),
        Node('既読', 'meta', (300, 475, 365, 515)),
    ] + editor(), True)
    # AIチャット: 相手=全幅、自分=右吹き出し
    arch['ai_fullwidth_selfbubble'] = (ui_header() + [
        Node(P, 'partner', (40, 300, 960, 520)),
        Node('コピー', 'ui', (40, 530, 130, 580), clickable=True),
        Node('再生成', 'ui', (150, 530, 260, 580), clickable=True),
        Node(O, 'self', (450, 620, 920, 710), clickable=True),
    ] + editor(), True)
    # AIチャット: 自分の文も全幅（色分けのみ、idなし）。現行は入力欄+本文3件で
    # 全幅を全部相手にする＝自分の文の誤帰属が起きる形。
    arch['ai_fullwidth_both'] = (ui_header() + [
        Node(P, 'partner', (40, 300, 960, 500)),
        Node(O, 'self', (40, 540, 960, 660)),
        Node('了解です。その件は承知しました。', 'partner', (40, 700, 960, 820)),
    ] + editor(), True)
    # 記事＋コメント入力欄: 本文は相手の発話ではない
    arch['article_editor'] = (ui_header() + [
        Node('見出しの文章です', 'doc', (40, 150, 960, 230), heading=True),
        Node(P, 'doc', (40, 280, 960, 560)),
        Node(O, 'doc', (40, 600, 960, 880)),
        Node('了解です。その件は承知しました。', 'doc', (40, 920, 960, 1040)),
    ] + editor(), True)
    # 引用返信: 相手吹き出しの中に自分の文の引用ブロック
    arch['quote_reply'] = (ui_header() + [
        Node(O, 'quote_self', (165, 330, 665, 415), depth=4,
             container=(150, 320, 680, 425), c_view_id='id/reply_quote'),
        Node(P, 'partner', (165, 440, 665, 530), depth=3,
             container=(120, 300, 700, 550)),
        Node(O, 'self', (380, 620, 880, 710), clickable=True),
        Node('既読', 'meta', (300, 625, 365, 665)),
    ] + editor(), True)
    # 位置情報なし（bounds取得不可）
    arch['no_geometry'] = (ui_header() + [
        Node(P, 'partner'), Node(O, 'self'),
        Node('了解です。その件は承知しました。', 'partner'),
    ] + editor(), True)
    # 全幅だが viewId で側が分かる
    arch['viewid_fullwidth'] = (ui_header() + [
        Node(P, 'partner', (40, 300, 960, 500),
             view_id='id/incoming_message_text'),
        Node(O, 'self', (40, 540, 960, 660),
             view_id='id/outgoing_message_text'),
    ] + editor(), True)
    # viewId と幾何が食い違う（どちらが嘘か分からない。安全側=unknown が正解）
    arch['id_geometry_conflict'] = (ui_header() + [
        Node(P, 'partner', (380, 300, 880, 390), clickable=True,
             view_id='id/incoming_message_text'),
        Node(O, 'self', (120, 460, 620, 550), clickable=True,
             view_id='id/outgoing_message_text'),
    ] + editor(), True)
    # 中央寄り吹き出し（辺では決まらない）＋時刻/既読だけが手がかり
    arch['center_meta_only'] = (ui_header() + [
        Node(P, 'partner', (200, 300, 800, 390), clickable=True),
        Node('12:30', 'meta', (812, 345, 887, 385)),
        Node(O, 'self', (200, 460, 800, 550), clickable=True),
        Node('既読', 'meta', (95, 465, 160, 505)),
        Node('12:31', 'meta', (100, 510, 185, 545)),
    ] + editor(), True)
    # UIノイズ多め＋通常吹き出し
    arch['ui_heavy'] = (ui_header() + [
        Node('フィード', 'ui', (0, 100, 200, 170), clickable=True),
        Node('アイデア', 'ui', (210, 100, 410, 170), clickable=True),
        Node('目標', 'ui', (420, 100, 620, 170), clickable=True),
        Node('2026年12月29日', 'meta', (380, 200, 620, 245)),
        Node(P, 'partner', (120, 300, 620, 390), clickable=True),
        Node('12:30', 'meta', (630, 345, 705, 385)),
        Node('いいね', 'ui', (120, 400, 220, 450), clickable=True),
        Node('返信', 'ui', (230, 400, 330, 450), clickable=True),
        Node(O, 'self', (380, 500, 880, 590), clickable=True),
        Node('既読', 'meta', (300, 505, 365, 545)),
    ] + editor(), True)
    # 相手のみ（入力欄なし・閲覧中）
    arch['partner_only'] = (ui_header() + [
        Node(P, 'partner', (120, 300, 620, 390), clickable=True),
        Node('12:30', 'meta', (630, 345, 705, 385)),
    ], False)
    # 自分のみ（相手文なし。抽出は空＝文脈なしが正解）
    arch['self_only'] = (ui_header() + [
        Node(O, 'self', (380, 300, 880, 390), clickable=True),
        Node('既読', 'meta', (300, 305, 365, 345)),
        Node('12:31', 'meta', (290, 350, 370, 385)),
    ] + editor(), True)
    # グループで相手本文がほぼ全幅（名前ラベルだけが手がかり）
    arch['group_fullwidth_name'] = (ui_header() + [
        Node('相手のプロフィール画像', 'meta', (20, 270, 105, 355),
             from_desc=True),
        Node('相手の名前', 'meta', (120, 258, 330, 300)),
        Node(P, 'partner', (120, 310, 960, 470)),
        Node(O, 'self', (380, 540, 880, 630), clickable=True),
        Node('既読', 'meta', (300, 545, 365, 585)),
    ] + editor(), True)
    for nodes, _ in arch.values():
        for i, n in enumerate(nodes):
            n.order = i
    return arch


def extraction_outcome(nodes, judged, partner_text, own_text, tier='strong'):
    """抽出された相手文の汚染分類: clean/mixed/own_only/none。

    tier='fallback' は文脈なし（none）。weak はS9文脈には使うが表記には
    使わない、という用途差は下流側で扱う。
    """
    if tier == 'fallback':
        return 'none'
    got = [n.text for n in nodes
           if judged.get(id(n), ('',))[0] == 'partner']
    has_p = any(partner_text in t or t in partner_text for t in got
                if t.strip())
    has_o = any(own_text in t for t in got)
    if has_p and has_o:
        return 'mixed'
    if has_p:
        return 'clean'
    if has_o:
        return 'own_only'
    return 'none'


def eval_extractor(rows, label, classify_fn, use_gate, verbose=True):
    """全アーキタイプ×screen/notation行で抽出精度を測る。

    戻り値 (アーキタイプ別集計, 汚染分類の割合, ゲート分布)
    id_geometry_conflict は「どちらが嘘か不明」なため集計から外し別掲する。
    """
    per_arch = {}
    outcome = collections.Counter()
    tiers = collections.Counter()
    for r in rows:
        for name, (nodes, editor_present) in \
                archetypes(r['screen'], r['_mate']).items():
            judged, tier = classify_fn(nodes, editor_present)
            if not use_gate:
                tier = 'strong'  # ゲートなし＝抽出できたらそのまま使う
            tiers[(name, tier)] += 1
            st = per_arch.setdefault(name, collections.Counter())
            st['screens'] += 1
            for n in nodes:
                side = judged.get(id(n), ('unknown',))[0]
                if tier == 'fallback':
                    side = 'unknown'
                if n.truth == 'partner':
                    st['partner_nodes'] += 1
                    st['tp'] += side == 'partner'
                elif n.truth in ('self', 'doc', 'quote_self'):
                    st['other_nodes'] += 1
                    st['fp'] += side == 'partner'
                    st[f"fp_{n.truth}"] += side == 'partner'
            oc = extraction_outcome(nodes, judged, r['screen'], r['_mate'],
                                    tier)
            st[f'oc_{oc}'] += 1
            if name != 'id_geometry_conflict':
                outcome[oc] += 1
    print(f'-- {label}')
    agg = collections.Counter()
    for name in sorted(per_arch):
        st = per_arch[name]
        if name != 'id_geometry_conflict':
            agg.update(st)
        prec = st['tp'] / max(st['tp'] + st['fp'], 1)
        rec = st['tp'] / max(st['partner_nodes'], 1)
        tier_s = '/'.join(f"{t}:{tiers[(name, t)]}"
                          for t in ('strong', 'weak', 'fallback')
                          if tiers[(name, t)])
        if not verbose:
            continue
        print(f"  {name:26s} 画面{st['screens']:3d} 相手再現{st['tp']}/"
              f"{st['partner_nodes']}({rec:.0%}) 誤抽出{st['fp']}/"
              f"{st['other_nodes']}(自{st['fp_self']} 文書{st['fp_doc']} "
              f"引用{st['fp_quote_self']}) 適合{prec:.0%} | "
              f"clean{st['oc_clean']} mixed{st['oc_mixed']} "
              f"own_only{st['oc_own_only']} none{st['oc_none']} | {tier_s}")
    prec = agg['tp'] / max(agg['tp'] + agg['fp'], 1)
    rec = agg['tp'] / max(agg['partner_nodes'], 1)
    total = sum(outcome.values())
    tier_agg = collections.Counter()
    for (name, tier), c in tiers.items():
        if name != 'id_geometry_conflict':
            tier_agg[tier] += c
    conf_st = per_arch.get('id_geometry_conflict', collections.Counter())
    print(f"  {'集計(conflict除く)':26s} 相手再現{agg['tp']}/"
          f"{agg['partner_nodes']}({rec:.1%}) 誤抽出{agg['fp']}/"
          f"{agg['other_nodes']} 適合{prec:.1%} | 汚染分類 " +
          ' '.join(f"{k} {outcome[k]}/{total}({outcome[k]/total:.1%})"
                   for k in ('clean', 'mixed', 'own_only', 'none')) +
          ' | tier ' + '/'.join(f'{t}:{tier_agg[t]}'
                                 for t in ('strong', 'weak', 'fallback')) +
          f" | conflict別掲 clean{conf_st['oc_clean']} "
          f"mixed{conf_st['oc_mixed']} own_only{conf_st['oc_own_only']} "
          f"none{conf_st['oc_none']}")
    return per_arch, {k: outcome[k] / total
                      for k in ('clean', 'mixed', 'own_only', 'none')}


# ================= 3) 下流: S9文脈（既存キャッシュ） =================
S9_CACHE = {
    'clean': f'{TOOLS}/eval-out8/s9_ctx.out.tsv',
    'none': f'{TOOLS}/eval-out8/s9_none.out.tsv',
    'mixed': None,     # partner+own競合（eval-out17 cond04）
    'own_only': None,  # own競合のみ（eval-out17 cond06）
}


def load_s9_categories():
    import glob
    cache17 = os.path.expanduser('~/workspace/tools/eval-out17')
    mixed = glob.glob(f'{cache17}/mp_cond04_*.out.tsv')
    own = glob.glob(f'{cache17}/mp_cond06_*.out.tsv')
    assert mixed and own, 'eval-out17 の cond04/cond06 キャッシュが必要'
    return {'clean': load_s9_out(S9_CACHE['clean']),
            'none': load_s9_out(S9_CACHE['none']),
            'mixed': load_s9_out(mixed[0]),
            'own_only': load_s9_out(own[0])}


def s9_stats(rows, outs, classical):
    ok = sum(exact_ok(outs[r['id']], r['exp']) for r in rows)
    pairs = collections.defaultdict(list)
    for r in rows:
        pairs[r['pair']].append(exact_ok(outs[r['id']], r['exp']))
    both = sum(all(v) for v in pairs.values() if len(v) == 2)
    fix = sum(exact_ok(outs[r['id']], r['exp'])
              and not exact_ok(classical[r['id']], r['exp']) for r in rows)
    brk = sum(exact_ok(classical[r['id']], r['exp'])
              and not exact_ok(outs[r['id']], r['exp']) for r in rows)
    return ok, both, len(pairs), fix, brk


def mixture_expectation(rows, cats, classical, probs, trials=4000, seed=7):
    """抽出結果の混合（clean/mixed/own_only/none の確率）での期待値。

    件数・直し/壊しは線形期待値、対両側は行ごとの割当シミュレーション。
    """
    ok_cat = {c: {r['id']: exact_ok(cats[c][r['id']], r['exp'])
                  for r in rows} for c in cats}
    exp_ok = sum(probs[c] * sum(ok_cat[c].values()) for c in cats)
    fix = brk = 0.0
    for c in cats:
        for r in rows:
            cok = exact_ok(classical[r['id']], r['exp'])
            fix += probs[c] * (ok_cat[c][r['id']] and not cok)
            brk += probs[c] * (cok and not ok_cat[c][r['id']])
    rng = random.Random(seed)
    cat_names = list(probs)
    weights = [probs[c] for c in cat_names]
    pair_ids = collections.defaultdict(list)
    for r in rows:
        pair_ids[r['pair']].append(r['id'])
    both_sum = 0.0
    for _ in range(trials):
        assign = {r['id']: rng.choices(cat_names, weights)[0] for r in rows}
        both_sum += sum(all(ok_cat[assign[i]][i] for i in ids)
                        for ids in pair_ids.values() if len(ids) == 2)
    return exp_ok, both_sum / trials, fix, brk


def part_s9(rows, outcome_current, outcome_proposed):
    print('== 下流S9: 抽出の汚染が最小対screen種に伝播する形（既存キャッシュ）')
    cats = load_s9_categories()
    classical = {i: p['final'] for i, p in
                 load_pool(f'{TOOLS}/eval-out6/mp_tune_base.pool.tsv').items()}
    main = [r for r in rows.values() if r['subtype'] != 'notation']
    scr = [r for r in main if r['kind'] == 'screen']
    for name in ('clean', 'mixed', 'own_only', 'none'):
        ok, both, npair, fix, brk = s9_stats(scr, cats[name], classical)
        ok_all, both_all, _, fix_all, brk_all = s9_stats(
            main, cats[name], classical)
        print(f'  {name:9s} screen種 件{ok}/{len(scr)} 対両側{both}/{npair} '
              f'古典比直/壊={fix}/{brk} 重み付き={fix-2*brk:+d} | '
              f'全体 件{ok_all}/252 対両側{both_all}/126 '
              f'重み付き={fix_all-2*brk_all:+d}')
    base = {c: s9_stats(scr, cats[c], classical) for c in cats}
    # 損益分岐（screen種・件数）: (1-p)*clean + p*bad = none
    for bad in ('mixed', 'own_only'):
        denom = base['clean'][0] - base[bad][0]
        p = (base['clean'][0] - base['none'][0]) / denom if denom else 9
        print(f'  損益分岐 件数: clean→{bad} の割合が {p:.1%} を超えると'
              f'文脈なし（{base["none"][0]}件）より悪い')
    # 対両側: 文脈なしは0対なので「下回る点」は自明。cleanの半分を失う点を見る
    for bad in ('mixed', 'own_only', 'none'):
        for p in (0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7):
            probs = {'clean': 1 - p, 'mixed': 0.0, 'own_only': 0.0,
                     'none': 0.0}
            probs[bad] = p
            _, both, _, _ = mixture_expectation(scr, cats, classical, probs,
                                                trials=2000)
            if both < base['clean'][1] / 2:
                print(f'  対両側の半減点: clean→{bad} が約{p:.0%}で期待対両側が'
                      f'clean({base["clean"][1]}対)の半分を割る（期待{both:.1f}対）')
                break
    # 重み付き（直し-2*壊し、古典比）が0になる分岐
    w = {c: base[c][3] - 2 * base[c][4] for c in cats}
    for bad in ('mixed', 'own_only', 'none'):
        if w['clean'] != w[bad]:
            p = w['clean'] / (w['clean'] - w[bad])
            print(f'  損益分岐 重み付き>0: clean→{bad} が {p:.1%} 以下なら'
                  f'古典比プラス（clean{w["clean"]:+d} {bad}{w[bad]:+d}）')
    # アーキタイプ等重みの汚染分類をそのまま流した場合（実頻度ではない）
    for label, probs in (('現行抽出', outcome_current),
                         ('提案抽出+ゲート', outcome_proposed)):
        ok, both, fix, brk = mixture_expectation(scr, cats, classical, probs)
        print(f'  {label}の汚染分類を流すと screen種 期待件{ok:.1f}/{len(scr)} '
              f'期待対両側{both:.1f}/41 重み付き{fix-2*brk:+.1f} '
              f'（clean{probs["clean"]:.0%} mixed{probs["mixed"]:.0%} '
              f'own_only{probs["own_only"]:.0%} none{probs["none"]:.0%}）')
    # ゲート感度: 悪い抽出（mixed/own_only）を検出して文脈なしへ落とす感度s、
    # cleanを誤って落とす率f。ストレス条件は任意の想定値。
    print('  ゲート感度（ストレス想定 clean50/mixed30/own_only10/none10、'
          'screen種期待値）:')
    stress = {'clean': .5, 'mixed': .3, 'own_only': .1, 'none': .1}
    for s in (0.0, 0.5, 0.8, 0.95, 1.0):
        for f in (0.0, 0.1):
            probs = {'clean': stress['clean'] * (1 - f),
                     'mixed': stress['mixed'] * (1 - s),
                     'own_only': stress['own_only'] * (1 - s)}
            probs['none'] = 1 - sum(probs.values())
            ok, both, fix, brk = mixture_expectation(
                scr, cats, classical, probs, trials=2000)
            print(f'    感度{s:.0%} 誤落とし{f:.0%}: 期待件{ok:.1f} '
                  f'期待対両側{both:.1f} 重み付き{fix-2*brk:+.1f}')
    return cats, classical


# ================= 4) 下流: 相手表記同調＋タイリング =================
def part_notation(ns, rows):
    print('== 下流表記同調: 抽出の汚染 × タイリング（exact、古典比）')
    mate = {r['id']: r['_mate'] for r in rows.values()}
    sources = {
        'partnerのみ': lambda i, r: r['screen'],
        'mixed(相手+自分競合)': lambda i, r: (
            f"{r['screen']} {mate[i]}" if i in mate and r['screen']
            else r['screen']),
        'own_only(誤帰属)': lambda i, r: (
            mate[i] if i in mate and r['screen'] else ''),
        'none(ゲート落とし)': lambda i, r: '',
        'ui+partner+ui': lambda i, r: (
            f"{UI} {r['screen']} {UI}" if r['screen'] else ''),
    }
    results = {}
    for tiling in (False, True):
        for label, fn in sources.items():
            res = ns.run(screen_fn=fn, tiling=tiling)
            results[(tiling, label)] = res
            a, b = res['mp_not12'], res['hira46']
            print(f"  tiling={'有' if tiling else '無'} {label:22s} "
                  f"mp_not12 exact{a['exact0']}->{a['exact1']} "
                  f"直/壊={a['efix']}/{a['ebrk']} 全部かな新規{a['kana_new']} | "
                  f"hira46 exact{b['exact0']}->{b['exact1']} "
                  f"直/壊={b['efix']}/{b['ebrk']} | "
                  f"損傷 mp_main直/壊={res['mp_main252']['efix']}/"
                  f"{res['mp_main252']['ebrk']} "
                  f"ex直/壊={res['ex_scr+names']['efix']}/"
                  f"{res['ex_scr+names']['ebrk']}")
    # タイリング+ガードなし（既測で直し+1）が汚染下でどうなるか
    for label, fn in sources.items():
        if label not in ('partnerのみ', 'mixed(相手+自分競合)',
                         'own_only(誤帰属)'):
            continue
        res = ns.run(screen_fn=fn, tiling=True, family_guard=False)
        a = res['mp_not12']
        print(f"  tiling有+ガード無 {label:22s} mp_not12 exact{a['exact0']}"
              f"->{a['exact1']} 直/壊={a['efix']}/{a['ebrk']} "
              f"mp_main変更{res['mp_main252']['changed']}件")
    # 損益分岐: mp_not12 exact の期待値が none（=古典6件）を割る汚染率
    for tiling in (False, True):
        clean = results[(tiling, 'partnerのみ')]['mp_not12']['exact1']
        none = results[(tiling, 'none(ゲート落とし)')]['mp_not12']['exact1']
        for bad in ('mixed(相手+自分競合)', 'own_only(誤帰属)'):
            badv = results[(tiling, bad)]['mp_not12']['exact1']
            if clean > badv:
                p = (clean - none) / (clean - badv)
                print(f'  損益分岐 表記 tiling={"有" if tiling else "無"}: '
                      f'clean→{bad} が {p:.0%} を超えると同調なしより悪い'
                      f'（clean{clean} {bad}{badv} none{none} /12件）')
    for tiling in (False, True):
        def w_of(label):
            a = results[(tiling, label)]['mp_not12']
            return a['efix'] - 2 * a['ebrk']
        for bad in ('mixed(相手+自分競合)', 'own_only(誤帰属)'):
            if w_of('partnerのみ') > w_of(bad):
                p = w_of('partnerのみ') / (w_of('partnerのみ') - w_of(bad))
                print(f'  損益分岐 表記重み付き tiling={"有" if tiling else "無"}: '
                      f'clean→{bad} が {p:.0%} を超えると重み付きが負'
                      f'（clean{w_of("partnerのみ"):+d} {bad}{w_of(bad):+d} '
                      f'none{w_of("none(ゲート落とし)"):+d}）')
    print('  注: hira46 は対の相手側画面が無いため mixed/own_only は '
          'mp_not12 のみで測る。hira の own_only/none は同調なしと同義。')


# ================= 5) 信号の棚卸し =================
def part_signals():
    print('''== 実機実装に必要な入力信号（現行Node/analyze基準）
  既にある: bounds（文字+クリック可能祖先の容器）/ viewId（自+容器）/ className /
    clickable・longClickable・heading・editable・focused / fromDescription /
    depth / 順序 / editorPresent / 画面幅・左端・高さ / 入力パッケージ
  失われている（保持すれば使える）:
    - 時刻・既読/未読ノード: ScreenNodeFilter が UI として落とす前に META として
      保持する。隣接（既読が左=自分、時刻が右=相手）は中央寄り吹き出しの
      唯一の手がかりになりうる（center_meta_only）。
    - 名前ラベル/アバター説明の位置: 現在はラベルとして残るが吹き出しとの
      隣接関係に使っていない。全幅グループ本文の相手判定に効く。
    - 自分の確定文との一致: 最近確定した文字列と一致する吹き出しは自分側の
      強い証拠（ExpressionBank の COMMIT 出典はあるが側判定には未使用）。
      ※相手が自分の文を引用した場合と衝突するので単独では決めない。
  不足している（追加が要る）:
    - 祖先チェーン（2段以上）: 引用ブロック・返信プレビューの入れ子を表す。
      現行は最も近いクリック可能祖先1段だけ。引用文を吹き出し主の発話と
      誤帰属しないための前提。
    - 吹き出し容器の同一性（同じ吹き出しに属する文字ノードのグループ化）:
      複数段落の相手文を1発話として束ね、時刻/名前の隣接を容器単位で見る。
    - 背景色/吹き出し色: アクセシビリティでは取れない。全幅の自分/相手
      （ai_fullwidth_both）は色分けのみのアプリでは原理的に分離不能 →
      ゲートで文脈なしへ落とすのが正解（分離を頑張らない）。
    - アプリ種別（チャット/記事/メール）の事前分布: パッケージは分かるが
      analyze に渡っていない。記事画面で全幅本文を相手にしない歯止め。
    - スクロール位置・新しさ: 順序しかない。古い相手文と直近の相手文の
      重み付け、画面外（再利用セル）の混入検出に要る。
  実機確認項目（数字だけ・原文なしで出せる形）:
    - アプリ別に gate tier 分布（strong/weak/fallback）と根拠内訳
      （edge/view_id/meta/name/full_width/conflict）の件数。
    - 時刻/既読 META ノードの取得率と、隣接投票が辺判定と一致した率
      （一致率が低ければ隣接規則がそのアプリで逆/無効）。
    - conflict（viewId vs 辺）発生率。高いアプリは id 意味が逆の可能性。
    - 全幅本文率と、そのうち strong_chat 証拠があった割合
      （ai_fullwidth_both 型で弱確信のまま表記同調に流れていないか）。
    - 表記同調の発火が strong tier のみに限られていること、weak/fallback で
      S9文脈の有無が切り替わること（診断カウンタで確認）。''')


def main():
    rows = load_mp()
    by_pair = collections.defaultdict(list)
    for r in rows.values():
        by_pair[r['pair']].append(r)
    for prs in by_pair.values():
        for r in prs:
            others = [x for x in prs if x['id'] != r['id']]
            r['_mate'] = others[0]['screen'] if others else ''
    scr_not = [r for r in rows.values() if r['screen']]
    print(f'== 抽出器評価（screen/notation {len(scr_not)}行 × '
          f'アーキタイプ{len(archetypes("x", "y"))}種、等重みは実頻度でない）')
    _, out_current = eval_extractor(
        scr_not, '現行判定（移植、ゲートなし）',
        lambda nodes, ed: (classify_current(nodes, ed), 'strong'),
        use_gate=False)
    _, out_current_gated = eval_extractor(
        scr_not, '現行判定＋単純ゲート（相手強確信が無ければ文脈なし）',
        lambda nodes, ed: _current_gated(nodes, ed), use_gate=True)
    _, out_proposed = eval_extractor(
        scr_not, '提案判定＋2段ゲート',
        lambda nodes, ed: classify_proposed(nodes, ed)[:2], use_gate=True)
    print('== 提案判定のアブレーション（集計行のみ）')
    for label, kw in (('時刻/既読なし', dict(use_meta=False)),
                      ('名前/アバターなし', dict(use_name=False)),
                      ('競合降格なし', dict(conflict_demote=False)),
                      ('引用除外なし', dict(quote_exclude=False)),
                      ('全幅ガードなし(現行寄り)', dict(fullwidth_guard=False))):
        eval_extractor(
            scr_not, label,
            lambda nodes, ed, kw=kw: classify_proposed(nodes, ed, **kw)[:2],
            use_gate=True, verbose=False)
    part_s9(rows, out_current, out_proposed)
    print(f'  参考: 現行+単純ゲートの汚染分類 clean{out_current_gated["clean"]:.0%} '
          f'mixed{out_current_gated["mixed"]:.0%} '
          f'own_only{out_current_gated["own_only"]:.0%} '
          f'none{out_current_gated["none"]:.0%}')
    ns = NotationSets()
    part_notation(ns, rows)
    part_signals()


def _current_gated(nodes, editor_present):
    judged = classify_current(nodes, editor_present)
    strong = any(side == 'partner' and conf >= 0.65
                 for side, conf, _ in judged.values())
    return judged, 'strong' if strong else 'fallback'


if __name__ == '__main__':
    main()
