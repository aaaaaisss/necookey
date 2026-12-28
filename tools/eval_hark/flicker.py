#!/usr/bin/env python3
"""ちらつき評価（接頭辞安定性、2026-12-27）。

読みを1字ずつ伸ばした接頭辞列（最小対調整用264件＋big先頭100件、
報告用候補80対は含まない）で1位表記の動きを測る。

指標:
- 反転率: 接頭辞を1字伸ばしたとき、確定済み部分（末尾区間を除く表記）が
  変わった割合。末尾の未完成区間が伸びるのは当然なので除く。
  区間は scores.tsv の tokens（古典最終が無い接頭辞は stages の最終表記で代替し、
  末尾1字分を除いた接頭一致で近似する）。
- 停止時反転: 同じ読みで pool50（打鍵中）と pool200（停止時）の1位が違う割合。
  停止時再変換を表示に反映した場合の「止まったら跳ねる」率。
- 最終一致: 全文読みで pool50/pool200 の1位が正解（exact）と一致する割合。

既定挙動は変えない（オフライン測定のみ）。
"""
import sys, os, collections
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from s9_verify import TOOLS
from ev2 import nfkc


def load_stages(path):
    d = {}
    for line in open(path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id':
            continue
        d[f[0]] = f[-1]  # screenpair = 最終1位
    return d


def load_tokens(scores_path):
    """id -> (表記, tokens, readings)。h57順位0ではなく最終表記に一致する行は
    呼び出し側で選ぶため全行持つ。"""
    d = collections.defaultdict(list)
    for line in open(scores_path, encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        if f[0] == 'id' or len(f) < 6:
            continue
        d[f[0]].append((f[2], f[4].split('/'), f[5].split('/')))
    return d


def settled_prefix(final, tokens_readings):
    """末尾区間を除いた確定済み表記。区間が取れなければ末尾2字を除く近似。"""
    hit = next((x for x in tokens_readings if nfkc(x[0]) == nfkc(final)), None)
    if hit is None:
        return None  # 区間が取れない接頭辞は数えない（近似で水増ししない）
    if len(hit[1]) < 2:
        return ''
    return ''.join(hit[1][:-1])


def main():
    base = f'{TOOLS}/eval-out12'
    rows = {}
    for line in open(f'{base}/prefix_in.tsv', encoding='utf-8'):
        f = line.rstrip('\n').split('\t')
        sid, k = f[0].rsplit('@', 1)
        rows.setdefault(sid, []).append((int(k), f[3], f[4]))
    for sid in rows:
        rows[sid].sort()

    results = {}
    for name in ('prefix_pool50', 'prefix_pool200'):
        stages = load_stages(f'{base}/{name}.stages.tsv')
        tokens = load_tokens(f'{base}/{name}.scores.tsv')
        flips = steps = 0
        flip_examples = []
        for sid, prefs in rows.items():
            prev_settled = None
            for k, reading, _exp in prefs:
                final = stages.get(f'{sid}@{k}', '')
                settled = settled_prefix(final, tokens.get(f'{sid}@{k}', []))
                if settled is None:
                    continue
                if prev_settled:
                    steps += 1
                    # どちらも他方の接頭辞でないときだけ反転（末尾区間の
                    # 合流で確定部が縮むのは反転ではない）
                    if settled and not settled.startswith(prev_settled) \
                            and not prev_settled.startswith(settled):
                        flips += 1
                        if len(flip_examples) < 8:
                            flip_examples.append((sid, k, prev_settled, settled, final))
                if settled:
                    prev_settled = settled
        results[name] = stages
        print(f'{name}: 接頭辞ステップ{steps} 確定部反転{flips} '
              f'反転率{flips / max(steps, 1):.3f}')
        for ex in flip_examples:
            print(f'  反転例 {ex[0]}@{ex[1]} {ex[2]} -> {ex[3]} (1位={ex[4]})')

    # 停止時反転: 全文読み（最大k）で pool50 vs pool200
    same = diff = exact50 = exact200 = n = 0
    diff_examples = []
    for sid, prefs in rows.items():
        k, _reading, exp = prefs[-1]
        a = results['prefix_pool50'].get(f'{sid}@{k}', '')
        b = results['prefix_pool200'].get(f'{sid}@{k}', '')
        n += 1
        exact50 += nfkc(a) == nfkc(exp)
        exact200 += nfkc(b) == nfkc(exp)
        if nfkc(a) == nfkc(b):
            same += 1
        else:
            diff += 1
            if len(diff_examples) < 10:
                diff_examples.append((sid, exp, a, b))
    print(f'全文{n}件: pool50 exact{exact50} pool200 exact{exact200} '
          f'停止時反転{diff} ({diff / max(n, 1):.3f})')
    for ex in diff_examples:
        print(f'  停止時反転例 {ex[0]} 正解={ex[1]} pool50={ex[2]} pool200={ex[3]}')

    # 接頭辞全体でも pool50 vs pool200 の1位一致率（停止がどこで起きても）
    all_same = all_diff = 0
    for sid, prefs in rows.items():
        for k, _r, _e in prefs:
            a = results['prefix_pool50'].get(f'{sid}@{k}', '')
            b = results['prefix_pool200'].get(f'{sid}@{k}', '')
            if nfkc(a) == nfkc(b):
                all_same += 1
            else:
                all_diff += 1
    print(f'全接頭辞{all_same + all_diff}件: pool50/200 1位一致{all_same} '
          f'不一致{all_diff} ({all_diff / max(all_same + all_diff, 1):.3f})')


if __name__ == '__main__':
    main()
