#!/usr/bin/env python3
"""S9モデルマニフェスト生成・照合（雛形の実体化）。

使い方:
  生成: python3 s9_manifest.py write <lex.bin> <model.bin> [--from 出典] [--out manifest.json]
  照合: python3 s9_manifest.py verify <manifest.json> <dir>

マジック（KKL2/KKM1）だけで見分ける現行方式では、途中で切れたファイルや
lex/model の版の組み合わせ違いを検出できない。size + SHA-256 を記録し、
読み込み・同梱コピーのどちらでも照合してから開くための土台。
帰属（モデル CC BY 4.0 / 辞書 CC BY-SA 4.0）はマニフェストに含める。
"""
import argparse
import hashlib
import json
import os
import sys
from datetime import datetime, timezone

ROLES = {
    b"KKL2": ("lexicon", "CC BY-SA 4.0", "shuntelligence (shuntilettuce) dictionary"),
    b"KKM1": ("model", "CC BY 4.0", "shuntelligence (shuntilettuce) model"),
}


def describe(path):
    h = hashlib.sha256()
    size = 0
    magic = b""
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            if not magic:
                magic = chunk[:4]
            h.update(chunk)
            size += len(chunk)
    if magic not in ROLES:
        raise SystemExit(f"unknown magic {magic!r} in {path}")
    role, license_, attribution = ROLES[magic]
    return {
        "role": role,
        "file_name": os.path.basename(path),
        "size_bytes": size,
        "sha256": h.hexdigest(),
        "magic": magic.decode(),
        "license": license_,
        "attribution": attribution,
    }


def cmd_write(args):
    files = [describe(p) for p in args.files]
    roles = {f["role"] for f in files}
    if roles != {"lexicon", "model"}:
        raise SystemExit(f"need one lexicon and one model, got {sorted(roles)}")
    manifest = {
        "schema": "necookey-s9-model-manifest/1",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "engine": {
            "name": "S9 (shuntelligence kana-kanji engine)",
            "source_repo": "shuntilettuce/Japanese-IME-for-HarmonyOS-next",
            "source_commit": "0f58258",
            "native_library": "libs9.so",
            "abi": ["arm64-v8a"],
        },
        "files": sorted(files, key=lambda f: f["role"]),
        "provenance": {
            "obtained_from": args.obtained_from or "",
            "obtained_at": datetime.now(timezone.utc).date().isoformat(),
            "distribution": args.distribution,
            "notes": "",
        },
        "compatibility": {
            "lexicon_model_pair": " + ".join(
                f["file_name"] for f in sorted(files, key=lambda f: f["role"])
            ),
            "verified_with": args.verified_with or "",
            "fallback": "On size/sha256/magic mismatch: do not open; "
            "show re-load guidance in settings; classical conversion continues.",
        },
        "attribution_display": {
            "settings_text": "AIモデル: shuntelligence (shuntilettuce) CC BY 4.0 / 辞書: CC BY-SA 4.0",
            "license_text_location": "",
        },
    }
    out = json.dumps(manifest, ensure_ascii=False, indent=2)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(out + "\n")
    else:
        print(out)


def cmd_verify(args):
    with open(args.manifest, encoding="utf-8") as f:
        manifest = json.load(f)
    ok = True
    for entry in manifest["files"]:
        path = os.path.join(args.dir, entry["file_name"])
        if not os.path.exists(path):
            print(f"MISSING {entry['file_name']}")
            ok = False
            continue
        actual = describe(path)
        bad = [k for k in ("size_bytes", "sha256", "magic", "role") if actual[k] != entry[k]]
        for key in bad:
            print(f"MISMATCH {entry['file_name']} {key}: manifest={entry[key]} actual={actual[key]}")
            ok = False
        if not bad:
            print(f"OK {entry['file_name']} ({entry['role']}, {entry['size_bytes']} bytes)")
    sys.exit(0 if ok else 1)


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    w = sub.add_parser("write")
    w.add_argument("files", nargs=2)
    w.add_argument("--from", dest="obtained_from", default="")
    w.add_argument("--distribution", choices=["manual-load", "bundled"], default="manual-load")
    w.add_argument("--verified-with", default="")
    w.add_argument("--out", default="")
    w.set_defaults(fn=cmd_write)
    v = sub.add_parser("verify")
    v.add_argument("manifest")
    v.add_argument("dir")
    v.set_defaults(fn=cmd_verify)
    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
