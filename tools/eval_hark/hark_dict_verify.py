import os, sys, collections
sys.path.insert(0, os.path.expanduser("~/workspace/projects/necookey-hark/tools/eval_hark"))
from s9dict_classical_shadow import Lex, DEV_SYS, DEV_CORE, S9_LEX, load_big, is_kana, to_kata

rows = load_big()
devsys, devcore, s9 = Lex(DEV_SYS), Lex(DEV_CORE), Lex(S9_LEX)
diff = s9.tuples - devsys.tuples
aux = devcore.tuples - devsys.tuples  # 補助辞書由来（systemに無いcore辺）
print(f"diff={len(diff)} aux={len(aux)}")

PROPER = set(range(1920, 1930))  # 固有名詞 一般/人名/地域/組織

def tile_flags(index, tuples_mark, reading, gold):
    """goldをタイルできるか＋その際 使いうる辺の属性。DPで到達可能性の集合を伝播。
    戻り: (tileable, can_use_proper, must_use_marked) marked=tuples_mark内の辺必須か"""
    n, m = len(reading), len(gold)
    # state (rp,gp) -> set of (used_proper, used_marked)
    states = {(0,0): {(False,False)}}
    for rp in range(n+1):
        for gp in range(m+1):
            cur = states.get((rp,gp))
            if not cur: continue
            # 辞書辺
            for e in range(rp+1, min(n, rp+16)+1):
                if not is_kana(reading[e-1]): break
                lst = index.get(reading[rp:e])
                if not lst: continue
                for surf,lid,rid,cost in lst:
                    if cost>=32000: continue
                    if gold.startswith(surf, gp):
                        key=(e,gp+len(surf))
                        s=states.setdefault(key,set())
                        marked=(reading[rp:e],surf,lid,rid,cost) in tuples_mark
                        for up,um in cur:
                            s.add((up or lid in PROPER, um or marked))
            # かな1字・カタカナ・パススルー（属性なし）
            if rp<n:
                cands=[reading[rp]]
                if is_kana(reading[rp]):
                    for e in range(rp+1,min(n,rp+12)+1):
                        if not is_kana(reading[e-1]): break
                        cands.append(to_kata(reading[rp:e]))
                    for surf in cands:
                        if gold.startswith(surf,gp):
                            key=(rp+len(surf) if surf!=reading[rp] else rp+1, gp+len(surf))
                            # カタカナ長は読み長と一致
                            key=(rp+len(surf), gp+len(surf))
                            states.setdefault(key,set()).update(cur)
                else:
                    if gold.startswith(reading[rp],gp):
                        states.setdefault((rp+1,gp+1),set()).update(cur)
    fin = states.get((n,m), set())
    if not fin: return (False,False,False)
    return (True, all(up for up,_ in fin), all(um for _,um in fin))

conds = {}
for name in ["devcore","s9","s9p500","coreps9diffp500"]:
    outs=[]
    for line in open(os.path.expanduser(f"~/workspace/tools/eval-out-s9dict2/big_{name}.out.tsv"),encoding="utf-8"):
        p=line.rstrip("\n").split("\t"); outs.append(p[3] if len(p)>3 else "")
    conds[name]=outs
assert all(len(v)==4000 for v in conds.values())

def allkana(t): return bool(t) and all(is_kana(c) or c in "？?！!、。・ー" for c in t)

subsets = collections.defaultdict(list)
for i,(rid,reading,gold) in enumerate(rows):
    t_s9, proper_s9, _ = tile_flags(s9.index, diff, reading, gold)
    t_core, proper_core, must_aux = tile_flags(devcore.index, aux, reading, gold)
    if proper_s9 or proper_core: subsets["固有名詞辺が必須(gold組立)"].append(i)
    if must_aux: subsets["補助辞書辺が必須(gold組立)"].append(i)
    if t_core and not t_s9: subsets["coreでは組めるがs9では組めない(absent化)"].append(i)
    if not t_core and not t_s9: subsets["どちらでも組めない"].append(i)
    subsets["全体"].append(i)

for sname, idxs in subsets.items():
    print(f"\n[{sname}] n={len(idxs)}")
    base=conds["devcore"]
    for cname, outs in conds.items():
        exact=sum(outs[i]==rows[i][2] for i in idxs)
        ak=sum(allkana(outs[i]) for i in idxs)
        fix=sum(base[i]!=rows[i][2] and outs[i]==rows[i][2] for i in idxs)
        brk=sum(base[i]==rows[i][2] and outs[i]!=rows[i][2] for i in idxs)
        print(f"  {cname:18s} exact={exact} allkana={ak} vs devcore 直し={fix} 壊し={brk} 重み={fix-2*brk}")
