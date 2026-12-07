#!/usr/bin/env python3
"""生成 LynkScape OEM 增强版在 R2 上的最新版本清单（独立路径 oem-enhancer/）。"""
import argparse
import datetime
import hashlib
import json
import os
import sys

DEFAULT_KEY_PREFIX = "oem-enhancer"
PREVIEW_KEY_PREFIX = "oem-enhancer/preview"
CONTACT_LINE = "Cardesk 交流反馈群：170220182"


def with_contact_line(notes):
    body = (notes or "").strip()
    if body.startswith(CONTACT_LINE):
        return body
    return CONTACT_LINE + ("\n\n" + body if body else "")


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser(description="生成 LynkScape OEM 增强版 R2 更新清单")
    ap.add_argument("--apk", required=True, help="APK 路径")
    ap.add_argument("--version", required=True, help="版本号，如 2.0.5-preview")
    ap.add_argument("--code", type=int, required=True, help="versionCode，如 4391")
    ap.add_argument("--tag", default="", help="发布标记，如 v2.0.5-preview")
    ap.add_argument("--name", default="", help="展示标题")
    ap.add_argument("--notes", default="", help="更新说明文本")
    ap.add_argument("--notes-file", default="", help="更新说明文件")
    ap.add_argument("--key", default="", help="R2 对象 key，默认 <prefix>/<apk 文件名>")
    ap.add_argument("--key-prefix", default="", help="对象 key 前缀（默认按 --channel：oem-enhancer / oem-enhancer/preview）")
    ap.add_argument("--channel", default="preview", choices=["stable", "preview"], help="更新通道")
    ap.add_argument("--published-at", default="", help="发布时间（ISO8601）")
    ap.add_argument("--out", required=True, help="输出清单 JSON 路径")
    args = ap.parse_args()

    if not os.path.isfile(args.apk):
        sys.exit(f"APK 不存在：{args.apk}")

    notes = args.notes
    if args.notes_file and os.path.isfile(args.notes_file):
        with open(args.notes_file, "r", encoding="utf-8") as f:
            notes = f.read().strip()
    notes = with_contact_line(notes)

    prefix = args.key_prefix or (PREVIEW_KEY_PREFIX if args.channel == "preview" else DEFAULT_KEY_PREFIX)
    key = args.key or f"{prefix}/{os.path.basename(args.apk)}"
    published_at = args.published_at or datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    manifest = {
        "schema": 1,
        "channel": args.channel,
        "version": args.version,
        "versionCode": args.code,
        "tag": args.tag or ("v" + args.version),
        "name": args.name or f"LynkScape OEM {args.code} / {args.version}",
        "notes": notes,
        "publishedAt": published_at,
        "apk": {
            "name": os.path.basename(args.apk),
            "url": key,
            "size": os.path.getsize(args.apk),
            "sha256": sha256_of(args.apk),
        },
    }

    out_dir = os.path.dirname(os.path.abspath(args.out))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print(f"== 清单：{args.out}（通道 {args.channel}）")
    print(f"== 对象 key：{key}")
    print(f"== APK：{manifest['apk']['size']} 字节，sha256 {manifest['apk']['sha256']}")


if __name__ == "__main__":
    main()
