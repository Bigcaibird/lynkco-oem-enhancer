#!/usr/bin/env bash
# 把 CarDesk 融合进领克原厂桌面 ecarx.launcher3 的自动化打包脚本。
#
# 架构：
#   - 100% 保留原厂 ecarx.launcher3 的 classes.dex、res、lib、:appsvr（AppPane / AppPaneService）、
#     LauncherProvider、StartupReceiver 与 BaseActivity 开机广播（EAS_LAUNCH_BAT_*）；
#   - 将 CarDesk 编译产物注入为 classes2.dex（零三方库、零 XML 布局冲突），并合入必要资源与 Manifest 组件；
#   - 仅在 ecarx.launcher3.Launcher.smali 插入 onResume / onNewIntent 两个极薄钩子，
#     转发到 com.cardesk.launcher.FusedHost（支持融合模式 <-> 原厂桌面一键切换与崩溃自动熔断）；
#   - 提升 versionCode (>999) 并用同把 AOSP platform 证书签名，支持直接覆盖安装原厂桌面。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
CARDESK_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$CARDESK_DIR/.." && pwd)"

TOOLCHAIN="${CARDESK_TOOLCHAIN:-$ROOT_DIR/toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17.0.20.1+1/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAIN/sdk}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT_DIR/.gradle-home}"
GRADLE="${CARDESK_GRADLE:-$TOOLCHAIN/gradle-8.7/bin/gradle}"
BUILD_TOOLS="$TOOLCHAIN/sdk/build-tools/34.0.0"

OEM_APK="${OEM_APK:-$ROOT_DIR/Lynkco-AAOS28-820A-share-202611161049/extract/priv-app/ecarx.launcher3/base.apk}"
CARDESK_APK=""
OUT_APK="$CARDESK_DIR/dist/ecarx.launcher3-fused.apk"
SKIP_BUILD=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --oem-apk) OEM_APK="$2"; shift 2 ;;
    --cardesk-apk) CARDESK_APK="$2"; SKIP_BUILD=1; shift 2 ;;
    --out) OUT_APK="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

[[ -f "$OEM_APK" ]] || { echo "ERROR: OEM APK not found: $OEM_APK" >&2; exit 1; }
command -v apktool >/dev/null || { echo "ERROR: apktool not found" >&2; exit 1; }
[[ -x "$BUILD_TOOLS/zipalign" ]] || { echo "ERROR: zipalign not found in $BUILD_TOOLS" >&2; exit 1; }
[[ -x "$BUILD_TOOLS/apksigner" ]] || { echo "ERROR: apksigner not found in $BUILD_TOOLS" >&2; exit 1; }

PLATFORM_KEY="$CARDESK_DIR/platform-key/platform.pk8"
PLATFORM_CERT="$CARDESK_DIR/platform-key/platform.x509.pem"
[[ -f "$PLATFORM_KEY" && -f "$PLATFORM_CERT" ]] || {
  echo "ERROR: platform key/cert missing in $CARDESK_DIR/platform-key/" >&2
  exit 1
}

# 1. 编译 CarDesk（system 变体，package=ecarx.launcher3）
if [[ "$SKIP_BUILD" -eq 0 ]]; then
  echo "==> [1/6] Building CarDesk system APK (package=ecarx.launcher3)..."
  (cd "$CARDESK_DIR" && "$GRADLE" assembleSystem -PcardeskPackage=ecarx.launcher3 --offline)
fi

if [[ -z "$CARDESK_APK" ]]; then
  CARDESK_APK="$(find "$CARDESK_DIR/app/build/outputs/apk/system" -name "*.apk" | head -n 1)"
fi
[[ -f "$CARDESK_APK" ]] || { echo "ERROR: CarDesk APK not found: $CARDESK_APK" >&2; exit 1; }
echo "    CarDesk APK: $CARDESK_APK"

# 读取版本号，保证 > 999 以覆盖原厂 ecarx.launcher3 (versionCode=999)
VER_CODE="$(grep -E '^versionCode=' "$CARDESK_DIR/version.properties" | cut -d= -f2 | tr -d '[:space:]')"
VER_NAME="$(grep -E '^versionName=' "$CARDESK_DIR/version.properties" | cut -d= -f2 | tr -d '[:space:]')"
[[ -n "$VER_CODE" && "$VER_CODE" -gt 999 ]] || VER_CODE=4400
FUSED_VER_NAME="${VER_NAME:-2.0.4}-fused"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/cardesk-fused.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

echo "==> [2/6] Decoding OEM ecarx.launcher3..."
apktool d -f -o "$WORK/oem" "$OEM_APK" >/dev/null

echo "==> [3/6] Merging CarDesk assets, minimal res, and AndroidManifest..."
mkdir -p "$WORK/oem/assets" "$WORK/oem/res/drawable" "$WORK/oem/res/drawable-nodpi" "$WORK/oem/res/values"

# 拷贝 CarDesk assets（排除 .gitignore）
if [[ -d "$CARDESK_DIR/app/src/main/assets" ]]; then
  (cd "$CARDESK_DIR/app/src/main/assets" && tar --exclude='.gitignore' -cf - .) | (cd "$WORK/oem/assets" && tar -xf -)
fi

# 拷贝 CarDesk 仅有的 3 个 drawable 资源 + 应用图标（供原厂 AppPane 切回 CarDesk 使用）
cp "$CARDESK_DIR/app/src/main/res/drawable/ic_cardesk.xml" "$WORK/oem/res/drawable/ic_cardesk.xml"
cp "$CARDESK_DIR/app/src/main/res/drawable/launch_background.xml" "$WORK/oem/res/drawable/launch_background.xml"
cp "$CARDESK_DIR/app/src/main/res/drawable-nodpi/qq_group_qr.webp" "$WORK/oem/res/drawable-nodpi/qq_group_qr.webp"
cp "$CARDESK_DIR/app/src/main/res/mipmap-xxhdpi/ic_launcher.png" "$WORK/oem/res/drawable-nodpi/ic_cardesk_launcher.png"

# 写入独立命名的 CardeskAppTheme，避免与原厂 AppTheme 冲突
cat > "$WORK/oem/res/values/cardesk_themes.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="CardeskAppTheme" parent="@android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">@drawable/launch_background</item>
        <item name="android:windowFullscreen">true</item>
        <item name="android:windowContentOverlay">@null</item>
        <item name="android:statusBarColor">#00000000</item>
        <item name="android:navigationBarColor">#00000000</item>
        <item name="android:windowLayoutInDisplayCutoutMode">shortEdges</item>
    </style>
</resources>
EOF

# 合并 AndroidManifest.xml + 注入 Launcher.smali 钩子 + 更新 apktool.yml
python3 - "$WORK/oem" "$VER_CODE" "$FUSED_VER_NAME" "$CARDESK_DIR/app/src/main/res/values/strings.xml" <<'PY'
import os
import re
import sys
import xml.etree.ElementTree as ET

oem_dir, ver_code, ver_name, strings_xml = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]

app_label = "LynkScape 桌面"
if os.path.isfile(strings_xml):
    st_root = ET.parse(strings_xml).getroot()
    for s in st_root.findall("string"):
        if s.get("name") == "app_name" and s.text:
            app_label = s.text.strip()
            break

# --- 1. 合并 AndroidManifest.xml ---
ANDROID_NS = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", ANDROID_NS)
A = f"{{{ANDROID_NS}}}"

manifest_path = os.path.join(oem_dir, "AndroidManifest.xml")
tree = ET.parse(manifest_path)
root = tree.getroot()

existing_perms = {
    el.get(A + "name")
    for el in root.findall("uses-permission")
    if el.get(A + "name")
}

extra_perms = [
    "android.permission.QUERY_ALL_PACKAGES",
    "android.permission.MEDIA_CONTENT_CONTROL",
    "android.permission.BLUETOOTH",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.RECORD_AUDIO",
    "android.permission.MODIFY_AUDIO_SETTINGS",
    "android.permission.WAKE_LOCK",
    "android.permission.CHANGE_WIFI_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.INTERNAL_SYSTEM_WINDOW",
    "android.permission.CHANGE_OVERLAY_PACKAGES",
    "android.permission.STATUS_BAR_SERVICE",
    "android.permission.INSTALL_PACKAGES",
    "android.permission.DELETE_PACKAGES",
    "android.permission.WRITE_SECURE_SETTINGS",
    "android.permission.WRITE_SETTINGS",
    "android.permission.TETHER_PRIVILEGED",
    "android.permission.NETWORK_SETTINGS",
    "android.permission.CHANGE_NETWORK_STATE",
    "android.permission.MANAGE_USB",
    "android.permission.REBOOT",
    "android.permission.INJECT_EVENTS",
    "android.permission.EXPAND_STATUS_BAR",
    "android.permission.STATUS_BAR",
    "android.permission.DEVICE_POWER",
    "android.permission.MOUNT_UNMOUNT_FILESYSTEMS",
    "android.permission.SET_APPOP",
]

app_el = root.find("application")
assert app_el is not None, "Missing <application> in OEM AndroidManifest.xml"
app_idx = list(root).index(app_el)

for perm in extra_perms:
    if perm not in existing_perms:
        el = ET.Element("uses-permission", {A + "name": perm})
        root.insert(app_idx, el)
        app_idx += 1

app_el.set(A + "usesCleartextTraffic", "true")

extra_components_xml = f"""
<components xmlns:android="http://schemas.android.com/apk/res/android">
    <activity
        android:name="com.cardesk.launcher.MainActivity"
        android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden|uiMode|density"
        android:exported="true"
        android:icon="@drawable/ic_cardesk_launcher"
        android:label="{app_label}"
        android:launchMode="singleTask"
        android:resizeableActivity="false"
        android:screenOrientation="landscape"
        android:theme="@style/CardeskAppTheme">
        <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent-filter>
    </activity>

    <service
        android:name="com.cardesk.launcher.core.media.MediaNotificationListener"
        android:exported="true"
        android:label="{app_label}"
        android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
        <intent-filter>
            <action android:name="android.service.notification.NotificationListenerService" />
        </intent-filter>
    </service>

    <service
        android:name="com.ecarx.qq.tool.service.MusicBridgeService"
        android:exported="true"
        android:label="{app_label}"
        android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
        <intent-filter>
            <action android:name="android.service.notification.NotificationListenerService" />
        </intent-filter>
    </service>

    <service
        android:name="com.cardesk.launcher.core.dock.GlobalDockService"
        android:exported="false"
        android:label="{app_label}" />

    <service
        android:name="com.cardesk.launcher.cluster.ClusterLyricsService"
        android:exported="false"
        android:label="{app_label}" />

    <provider
        android:name="com.cardesk.launcher.core.media.ArtworkProvider"
        android:authorities="ecarx.launcher3.artwork"
        android:exported="true"
        android:grantUriPermissions="true"
        android:label="{app_label}" />

    <provider
        android:name="com.cardesk.launcher.core.update.ApkFileProvider"
        android:authorities="ecarx.launcher3.apkprovider"
        android:exported="false"
        android:grantUriPermissions="true" />

    <receiver
        android:name="com.cardesk.launcher.core.SystemOps$InstallResultReceiver"
        android:exported="false">
        <intent-filter>
            <action android:name="com.cardesk.launcher.action.INSTALL_COMMIT" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.core.TaskReceiver"
        android:exported="false" />

    <receiver
        android:name="com.cardesk.launcher.BootReceiver"
        android:enabled="true"
        android:exported="true">
        <intent-filter>
            <action android:name="android.intent.action.BOOT_COMPLETED" />
            <action android:name="android.intent.action.LOCKED_BOOT_COMPLETED" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.ui.OemKeyReceiver"
        android:enabled="true"
        android:exported="true">
        <intent-filter android:priority="2147483647">
            <category android:name="android.intent.category.DEFAULT" />
            <action android:name="android.intent.action.MEDIA_BUTTON" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RVOICEASSIST_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_CUSTOM_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RSRC_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RCALL_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RMULTIFUNCTION_EVENT" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.FusedHost$ModeSwitchReceiver"
        android:enabled="true"
        android:exported="true">
        <intent-filter>
            <action android:name="ecarx.launcher3.ACTION_FUSED_MODE" />
        </intent-filter>
    </receiver>
</components>
"""

comp_root = ET.fromstring(extra_components_xml)
existing_names = {el.get(A + "name") for el in app_el if el.get(A + "name")}
for child in comp_root:
    if child.get(A + "name") not in existing_names:
        app_el.append(child)

tree.write(manifest_path, encoding="utf-8", xml_declaration=True)

# --- 2. 注入极薄钩子到 ecarx/launcher3/Launcher.smali ---
launcher_smali = os.path.join(oem_dir, "smali", "ecarx", "launcher3", "Launcher.smali")
with open(launcher_smali, "r", encoding="utf-8") as f:
    smali_text = f.read()

assert "onResume()V" not in smali_text, "Unexpected existing onResume in Launcher.smali"
assert "onNewIntent(Landroid/content/Intent;)V" not in smali_text, "Unexpected existing onNewIntent in Launcher.smali"

hook_methods = """
.method protected onResume()V
    .locals 0

    invoke-super {p0}, Lecarx/launcher3/BaseActivity;->onResume()V

    invoke-static {p0}, Lcom/cardesk/launcher/FusedHost;->onOemLauncherResume(Landroid/app/Activity;)V

    return-void
.end method

.method protected onNewIntent(Landroid/content/Intent;)V
    .locals 0

    invoke-super {p0, p1}, Lecarx/launcher3/BaseActivity;->onNewIntent(Landroid/content/Intent;)V

    invoke-static {p0, p1}, Lcom/cardesk/launcher/FusedHost;->onOemLauncherNewIntent(Landroid/app/Activity;Landroid/content/Intent;)V

    return-void
.end method
"""

with open(launcher_smali, "w", encoding="utf-8") as f:
    f.write(smali_text.rstrip() + "\n" + hook_methods)

# --- 2b. 解除 EcarxAppFilter 对自身包名 ecarx.launcher3 的过滤，使 CarDesk 图标出现在原厂 AppPane ---
filter_smali = os.path.join(oem_dir, "smali", "ecarx", "launcher3", "EcarxAppFilter.smali")
with open(filter_smali, "r", encoding="utf-8") as f:
    filter_text = f.read()

target_skip = 'const-string v0, "ecarx.launcher3"'
assert target_skip in filter_text, "Expected self-package skip in EcarxAppFilter.smali"
filter_text = filter_text.replace(target_skip, 'const-string v0, "ecarx.launcher3.__unused_skip__"', 1)
with open(filter_smali, "w", encoding="utf-8") as f:
    f.write(filter_text)

# --- 3. 更新 apktool.yml 中的 versionCode / versionName ---
yml_path = os.path.join(oem_dir, "apktool.yml")
with open(yml_path, "r", encoding="utf-8") as f:
    yml = f.read()

yml = re.sub(r"versionCode:\s*'?\d+'?", f"versionCode: {ver_code}", yml)
yml = re.sub(r"versionName:\s*.*", f"versionName: {ver_name}", yml)
with open(yml_path, "w", encoding="utf-8") as f:
    f.write(yml)

print(f"    Merged Manifest, hooked Launcher.smali, bumped versionCode={ver_code} ({ver_name})")
PY

echo "==> [4/6] Rebuilding patched OEM APK with apktool..."
apktool b -o "$WORK/oem-patched.apk" "$WORK/oem" >/dev/null

echo "==> [5/6] Injecting CarDesk classes.dex as classes2.dex..."
mkdir -p "$WORK/dex"
(cd "$WORK/dex" && unzip -q "$CARDESK_APK" 'classes*.dex')

# 计算原厂 APK 中已有的 dex 数量（正常为 1）
NEXT_IDX=2
for f in $(ls "$WORK/dex"/classes*.dex | sort -V); do
  TARGET_NAME="classes${NEXT_IDX}.dex"
  cp "$f" "$WORK/$TARGET_NAME"
  (cd "$WORK" && zip -q -u "$WORK/oem-patched.apk" "$TARGET_NAME")
  echo "    Added $TARGET_NAME ($(stat -f%z "$WORK/$TARGET_NAME") bytes)"
  NEXT_IDX=$((NEXT_IDX + 1))
done

echo "==> [6/6] Zipaligning and signing with AOSP platform key..."
mkdir -p "$(dirname "$OUT_APK")"
"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK/oem-patched.apk" "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --key "$PLATFORM_KEY" \
  --cert "$PLATFORM_CERT" \
  --out "$OUT_APK" \
  "$WORK/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK" | grep -E "Signer #1 certificate (DN|SHA-1)"
ls -lh "$OUT_APK"
echo "DONE: $OUT_APK"
