#!/usr/bin/env python3
"""将 820A 与 E03 Flyme Auto 风格 Dock 插件（XCSystemUIPlugin v2.0）上传到 Cloudflare R2 并更新 cardesk/apks.json。"""
import datetime
import hashlib
import json
import os
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJ_DIR = os.path.dirname(SCRIPT_DIR)
ROOT_DIR = os.path.dirname(PROJ_DIR)

sys.path.insert(0, SCRIPT_DIR)
from publish_r2 import R2, sha256_of


def load_r2_creds():
    ak = os.environ.get("R2_AK", "")
    sk = os.environ.get("R2_SK", "")
    if ak and sk:
        return ak, sk
    r2_txt = os.path.join(ROOT_DIR, "cardesk", "R2.txt")
    if os.path.exists(r2_txt):
        content = open(r2_txt, "r", encoding="utf-8").read()
        if "R2_AK='" in content and "R2_SK='" in content:
            ak = content.split("R2_AK='", 1)[1].split("'", 1)[0]
            sk = content.split("R2_SK='", 1)[1].split("'", 1)[0]
    if not ak or not sk:
        sys.exit("缺少凭据：未找到 R2_AK / R2_SK")
    return ak, sk


def main():
    account_id = "889bd2a63b8928674c13e38148873176"
    bucket = "file"
    ak, sk = load_r2_creds()
    r2 = R2(account_id, ak, sk)

    dist_dir = os.path.join(PROJ_DIR, "dist")
    now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    plugins = [
        {
            "target": "820a",
            "name": "820A Dock 栏系统插件 v2.3（Flyme Auto 风格 · 修复重启后第三方应用消失及应用升级被误删）",
            "file": "XCSystemUIPlugin-820A-753-v2.3-flyme-dock.apk",
            "path": os.path.join(dist_dir, "XCSystemUIPlugin-820A-flyme-dock.apk"),
            "key": "cardesk/apks/XCSystemUIPlugin-820A-753-v2.3-flyme-dock.apk",
        },
        {
            "target": "e03",
            "name": "E03 Dock 栏系统插件 v2.4（Flyme Auto 风格 · 修复双击 Home 进多任务、状态栏时钟时区/12-24h 显示及重启保留第三方应用）",
            "file": "XCSystemUIPlugin-E03-521-v2.4-flyme-dock.apk",
            "path": os.path.join(dist_dir, "XCSystemUIPlugin-E03-flyme-dock.apk"),
            "key": "cardesk/apks/XCSystemUIPlugin-E03-521-v2.4-flyme-dock.apk",
        },
    ]

    for info in plugins:
        fpath = info["path"]
        if not os.path.isfile(fpath):
            sys.exit(f"APK 不存在：{fpath}")
        fsize = os.path.getsize(fpath)
        fsha = sha256_of(fpath)
        info["size"] = fsize
        info["sha256"] = fsha
        info["addedAt"] = now_iso

        print(f"==> 上传 {info['key']} ({fsize} 字节, SHA={fsha[:12]}...)...")
        code, body = r2.put_file(bucket, info["key"], fpath, "application/vnd.android.package-archive")
        if code not in (200, 201):
            sys.exit(f"上传失败 {info['key']}: HTTP {code} {body[:200]}")
        rc, rbody = r2.get_bytes(bucket, info["key"])
        if rc != 200 or hashlib.sha256(rbody).hexdigest() != fsha:
            sys.exit(f"CDN 回读校验失败 {info['key']}: HTTP {rc}")
        print(f"    OK (回读校验通过): https://file.chuxi.bid/{info['key']}")

    print("==> 读取并更新 cardesk/apks.json...")
    code, raw = r2.get_bytes(bucket, "cardesk/apks.json")
    if code != 200:
        sys.exit(f"读取 cardesk/apks.json 失败: HTTP {code}")
    index_data = json.loads(raw.decode("utf-8"))
    old_items = index_data.get("items", [])

    new_files = {p["file"] for p in plugins}
    new_items = [
        {
            "name": p["name"],
            "file": p["file"],
            "key": p["key"],
            "size": p["size"],
            "sha256": p["sha256"],
            "addedAt": p["addedAt"],
        }
        for p in plugins
    ]
    for it in old_items:
        if it.get("file") not in new_files:
            new_items.append(it)

    index_data["updatedAt"] = now_iso
    index_data["items"] = new_items

    tmp_index = "/tmp/cardesk_apks_dock_v2.json"
    new_bytes = json.dumps(index_data, indent=2, ensure_ascii=False).encode("utf-8")
    with open(tmp_index, "wb") as f:
        f.write(new_bytes)

    code, body = r2.put_file(bucket, "cardesk/apks.json", tmp_index, "application/json")
    if code not in (200, 201):
        sys.exit(f"上传 cardesk/apks.json 失败: HTTP {code} {body[:200]}")

    rc, rbody = r2.get_bytes(bucket, "cardesk/apks.json")
    if rc != 200 or hashlib.sha256(rbody).hexdigest() != hashlib.sha256(new_bytes).hexdigest():
        sys.exit(f"cardesk/apks.json 回读校验失败: HTTP {rc}")
    print("    OK (回读校验通过): https://file.chuxi.bid/cardesk/apks.json")
    print("[SUCCESS] 820A + E03 Flyme Auto Dock 插件已全部推送至 R2 并更新清单！")


if __name__ == "__main__":
    main()
