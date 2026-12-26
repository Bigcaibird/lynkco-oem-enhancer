#!/usr/bin/env bash
set -euo pipefail

# 构建领克 820A 修改版 XCSystemUIPlugin.apk（Flyme Auto 极简风格统一布局版）：
# 1. 彻底接管 NavigationBarView 内部排版，摆脱原厂 136px 写死坐标，96/112/136px 全高度严格垂直居中；
# 2. 按审核通过的方案一布局：
#    [圆环 Home] [四宫格抽屉] [迷你媒体小卡] | [主驾座椅] [< 22.5° > 风量 < 23.0° >] [副驾座椅] [360] [App1] [App2]
# 3. 桌面在前台时全透明透出壁纸毛玻璃，应用在前台时自动切为带顶部 1px 发丝线的日夜磨砂底色；
# 4. 解除原厂底部 Dock 栏快捷应用编辑面板白名单限制，支持任意已安装第三方应用并圆角裁剪图标；
# 5. 动态计算座椅加热/通风浮层 X 坐标，确保重排后弹窗仍精准对齐在图标正上方。

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJ_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$PROJ_DIR/.." && pwd)"
TOOLCHAIN="$ROOT_DIR/toolchain"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17.0.20.1+1/Contents/Home}"
export PATH="$JAVA_HOME/bin:$PATH"
BUILD_TOOLS="$TOOLCHAIN/sdk/build-tools/34.0.0"
ANDROID_JAR="$TOOLCHAIN/sdk/platforms/android-29/android.jar"
PLATFORM_KEY="$ROOT_DIR/cardesk/platform-key/platform.pk8"
PLATFORM_CERT="$ROOT_DIR/cardesk/platform-key/platform.x509.pem"

BASE_APK="$PROJ_DIR/oem-base/XCSystemUIPlugin-820a.apk"
OUT_APK="$PROJ_DIR/dist/XCSystemUIPlugin-820A-thirdparty-dock.apk"
TARGET_VERSION_CODE="202612250"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) BASE_APK="$2"; shift 2 ;;
    --out)  OUT_APK="$2"; shift 2 ;;
    --version-code) TARGET_VERSION_CODE="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done

[[ -f "$BASE_APK" ]] || { echo "ERROR: base APK not found: $BASE_APK" >&2; exit 1; }
[[ -f "$ANDROID_JAR" ]] || { echo "ERROR: android.jar not found: $ANDROID_JAR" >&2; exit 1; }
[[ -f "$PLATFORM_KEY" ]] || { echo "ERROR: platform key not found: $PLATFORM_KEY" >&2; exit 1; }

WORK="$(mktemp -d /tmp/xc-plugin-820a.XXXXXX)"
trap 'rm -rf "$WORK"' EXIT

echo "==> [1/5] Compiling ThirdPartyDockHelper (Flyme Auto Dock Engine) -> classes2.dex..."
mkdir -p "$WORK/java/com/ecarx/systemui/plugin/panel" "$WORK/classes" "$WORK/dex"
cat > "$WORK/java/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.java" <<'JAVAEOF'
package com.ecarx.systemui.plugin.panel;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 领克 820A 修改版 XCSystemUIPlugin 核心引擎（Flyme Auto 极简风格）：
 * 1. 全自适应运行时布局引擎：摆脱原厂 136px 写死坐标，96/112/136px 及任意屏宽下所有元素严格垂直居中；
 * 2. 方案一布局（左→右）：
 *    [圆环 Home] [四宫格抽屉] [迷你媒体小卡] | [主驾座椅] [< 22.5° > 风量 < 23.0° >] [副驾座椅] [360] [App1] [App2]
 * 3. 原生透明/磨砂底栏（带 1px 顶部高光发丝线）与日夜自适应；
 * 4. 解除第三方应用白名单限制并圆角裁剪图标，完整保留原厂空调手势、长按编辑与座椅浮层精准定位。
 */
public final class ThirdPartyDockHelper {

    private static final int ICON_PX = 64;
    private static final float ICON_RADIUS = 15f;
    private static final int MATCH_DIRECT_BOOT_FLAGS =
            PackageManager.MATCH_DIRECT_BOOT_UNAWARE | PackageManager.MATCH_DIRECT_BOOT_AWARE;

    // 原厂 XCSystemUIPlugin 资源 ID（public.xml 精确值）
    private static final int ID_AC_CENTER = 0x7f07000a;
    private static final int ID_APP_PANE = 0x7f070025;
    private static final int ID_CENTER_VIEW = 0x7f070039;
    private static final int ID_DOCK_AC_1 = 0x7f070049;
    private static final int ID_DOCK_AC_2 = 0x7f07004a;
    private static final int ID_DOCK_AC_3 = 0x7f07004b;
    private static final int ID_DOCK_AC_4 = 0x7f07004c;
    private static final int ID_DOCK_APP_1 = 0x7f07004d;
    private static final int ID_DOCK_APP_2 = 0x7f07004e;
    private static final int ID_DOCK_APP_3 = 0x7f07004f;
    private static final int ID_DOCK_APP_4 = 0x7f070050;
    private static final int ID_DOCK_APP_5 = 0x7f070051;
    private static final int ID_FAN_LEVEL = 0x7f070057;
    private static final int ID_IMG_AUTO = 0x7f070065;
    private static final int ID_IMG_DELETE = 0x7f070066;
    private static final int ID_IMG_ICON = 0x7f070067;
    private static final int ID_LEFT_LINE = 0x7f070077;
    private static final int ID_RIGHT_LINE = 0x7f0700a1;
    private static final int ID_TEMP_LEFT = 0x7f0700d2;
    private static final int ID_TEMP_RIGHT = 0x7f0700d3;
    private static final int ID_TV_DEFAULT = 0x7f0700e5;
    private static final int ID_VIEW_AC = 0x7f0700f8;

    // 跨进程广播协议（与桌面 OemCardEnhancer / OemDockMediaBridge 对接）
    private static final String ACTION_DOCK_BG_STATE = "com.cardesk.oemdock.DOCK_BG_STATE";
    private static final String EXTRA_HOME_FOREGROUND = "home_foreground";
    private static final String EXTRA_CARDESK_DOCK_HOME = "cardesk_dock_home";

    private static final String ACTION_DOCK_MEDIA_STATE = "com.cardesk.oemdock.DOCK_MEDIA_STATE";
    private static final String ACTION_DOCK_MEDIA_ACTION = "com.cardesk.oemdock.DOCK_MEDIA_ACTION";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_ARTIST = "artist";
    private static final String EXTRA_PLAYING = "playing";
    private static final String EXTRA_PKG = "pkg";
    private static final String EXTRA_COVER_JPG = "cover_jpg";
    private static final String EXTRA_CMD = "cmd";

    private static final String TAG_LEFT_KEYS = "cardesk_dock_left_keys";
    private static final String TAG_MINI_MEDIA = "cardesk_dock_mini_media";

    // Flyme Auto 日夜配色规范
    private static final int DAY_ICON_COLOR = 0xEB14181F;
    private static final int NIGHT_ICON_COLOR = 0xF5F2F5FA;
    private static final int DAY_SUB_COLOR = 0x9914181F;
    private static final int NIGHT_SUB_COLOR = 0x99F2F5FA;
    private static final int DAY_DIVIDER_COLOR = 0x2414181F;
    private static final int NIGHT_DIVIDER_COLOR = 0x28FFFFFF;
    private static final int DAY_APP_BG_COLOR = 0xF0F3F6FA;
    private static final int NIGHT_APP_BG_COLOR = 0xEB12161E;
    private static final int DAY_HAIRLINE_COLOR = 0x1A000000;
    private static final int NIGHT_HAIRLINE_COLOR = 0x1CFFFFFF;

    // 1920px 基准横向规划（v3：无温度加减箭头 + 恢复内外循环/风向 + 温控防误触加宽间距）
    private static final float DESIGN_W = 1920f;
    private static final float LEFT_KEYS_START = 16f;
    private static final float LEFT_KEYS_WIDTH = 152f;
    private static final float HOME_CENTER_DESIGN = 52f;
    private static final float DRAWER_CENTER_DESIGN = 132f;
    private static final float SPLIT_KEYS_DESIGN = 92f;

    private static final float MEDIA_START = 180f;
    private static final float MEDIA_WIDTH = 312f;
    private static final float DIVIDER_LEFT_X = 508f;

    private static final float VIEW_AC_START = 522f;
    private static final float VIEW_AC_WIDTH = 946f; // 522 .. 1468
    private static final float AC1_REL_CENTER = 58f; // screen 580 (主驾座椅)
    private static final float AC2_REL_CENTER = 166f; // screen 688 (内外循环)
    private static final float AC_CENTER_W = 480f;    // centered in view_ac (22.5° / 风量 / 23.0° 中心距 ~146px)
    private static final float AC3_REL_CENTER = 780f; // screen 1302 (吹风方向)
    private static final float AC4_REL_CENTER = 888f; // screen 1410 (副驾座椅)

    private static final float DIVIDER_RIGHT_X = 1482f;
    private static final float APP1_CENTER = 1556f; // 360 AVM
    private static final float APP4_CENTER = 1694f; // 快捷应用 1
    private static final float APP5_CENTER = 1832f; // 快捷应用 2

    private static final Map<View, DockNavState> sNavStates = new WeakHashMap<View, DockNavState>();
    private static volatile WeakReference<ViewGroup> sActiveNavBarRef = new WeakReference<ViewGroup>(null);

    private ThirdPartyDockHelper() {}

    private static final class DockNavState {
        boolean homeForeground = true;
        boolean isNight = false;
        boolean editing = false;
        int lastW = -1;
        int lastH = -1;
        DockLeftKeysView leftKeys;
        DockMiniMediaView miniMedia;
        DockBgDrawable bgDrawable;
        BroadcastReceiver receiver;
        Context receiverCtx;
        View.OnLayoutChangeListener layoutListener;
    }

    private static boolean isExcluded(String pkg, String[] defaultApps) {
        if (TextUtils.isEmpty(pkg)) return true;
        if ("ecarx.launcher3".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.ecarx.systemui.plugin".equals(pkg)) {
            return true;
        }
        if (defaultApps != null) {
            for (String d : defaultApps) {
                if (pkg.equals(d)) return true;
            }
        }
        return false;
    }

    /** 将本机全部可启动第三方应用补入 PanelDataManager。 */
    public static void populateThirdPartyApps(
            Context ctx,
            List<String> installedThirdApps,
            HashMap<String, String> appNames,
            String[] defaultApps) {
        if (ctx == null || installedThirdApps == null) return;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent query = new Intent(Intent.ACTION_MAIN);
            query.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(query, MATCH_DIRECT_BOOT_FLAGS);
            if (list == null) return;
            Set<String> seen = new HashSet<String>(installedThirdApps);
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (isExcluded(pkg, defaultApps) || seen.contains(pkg)) continue;
                seen.add(pkg);
                installedThirdApps.add(pkg);
                if (appNames != null && !appNames.containsKey(pkg)) {
                    CharSequence label = ri.loadLabel(pm);
                    appNames.put(pkg, label != null ? label.toString() : pkg);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isSupportedThirdApp(Context ctx, String pkg, String[] defaultApps) {
        return !isExcluded(pkg, defaultApps);
    }

    public static boolean isPackageReplacing(Intent intent) {
        return intent != null && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
    }

    /**
     * 校验第三方应用是否已安装（兼容开机 Direct Boot 阶段）：
     * 先查缓存列表，未命中时带 MATCH_DIRECT_BOOT_UNAWARE | MATCH_DIRECT_BOOT_AWARE 兜底查 PackageManager，
     * 仅明确 NameNotFoundException 时返回 false，避免开机早期或瞬时异常误清空用户 Dock 配置。
     */
    public static boolean isInstalledThirdAppFixed(
            Context ctx,
            List<String> list,
            HashMap<String, String> appNames,
            String pkg) {
        if (TextUtils.isEmpty(pkg)) return false;
        if (list != null) {
            for (String item : list) {
                if (pkg.equals(item)) return true;
            }
        }
        if (ctx != null && !isExcluded(pkg, null)) {
            try {
                PackageManager pm = ctx.getPackageManager();
                android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, MATCH_DIRECT_BOOT_FLAGS);
                if (ai != null) {
                    if (list != null && !list.contains(pkg)) {
                        list.add(pkg);
                    }
                    if (appNames != null && !appNames.containsKey(pkg)) {
                        CharSequence label = ai.loadLabel(pm);
                        appNames.put(pkg, label != null ? label.toString() : pkg);
                    }
                    return true;
                }
            } catch (PackageManager.NameNotFoundException notFound) {
                return false;
            } catch (Throwable ignored) {
                return true;
            }
        }
        return false;
    }

    /**
     * 实时同步编辑面板可替换应用列表（彻底修复老车机 SharedPreferences 缓存导致新解锁第三方应用不显示、
     * 以及隐藏槽位 app2/app3 占用应用消失的问题）。
     */
    @SuppressWarnings("unchecked")
    public static void syncPanelAppPackages(Context ctx, List<String> panelApps) {
        if (ctx == null || panelApps == null) return;
        try {
            PackageManager pm = ctx.getPackageManager();
            // 1) 读取当前可见 Dock 应用槽位（820A: app1, app4, app5）
            Set<String> onVisibleDock = new HashSet<String>();
            try {
                Class<?> spCls = Class.forName("com.ecarx.systemui.plugin.panel.SharedPreferencesManager");
                Object spInst = spCls.getField("INSTANCE").get(null);
                Method getDock = spCls.getMethod("getDockIconData", Context.class, String.class);
                String[] visibleSlots = new String[] { "app1", "app4", "app5" };
                for (String slot : visibleSlots) {
                    Object v = getDock.invoke(spInst, ctx, slot);
                    if (v instanceof String && !TextUtils.isEmpty((String) v)) {
                        onVisibleDock.add(((String) v).trim());
                    }
                }
            } catch (Throwable ignored) {
            }

            // 2) 扫描本机全部可启动应用，并补全 PanelDataManager 名称映射与第三方列表
            Intent query = new Intent(Intent.ACTION_MAIN);
            query.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(query, MATCH_DIRECT_BOOT_FLAGS);
            Set<String> installedSet = new HashSet<String>();
            List<String> launchableOrder = new java.util.ArrayList<String>();
            HashMap<String, String> appNameMap = null;
            List<String> thirdList = null;
            try {
                Class<?> pdmCls = Class.forName("com.ecarx.systemui.plugin.panel.PanelDataManager");
                Object pdmInst = pdmCls.getMethod("getInstance").invoke(null);
                if (pdmInst != null) {
                    Object mObj = pdmCls.getMethod("getAppPackageNameMap").invoke(pdmInst);
                    if (mObj instanceof HashMap) appNameMap = (HashMap<String, String>) mObj;
                    Object tObj = pdmCls.getMethod("getInstallThirdAppPackage").invoke(pdmInst);
                    if (tObj instanceof List) thirdList = (List<String>) tObj;
                }
            } catch (Throwable ignored) {
            }

            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (isExcluded(pkg, null)) continue;
                    if (installedSet.add(pkg)) {
                        launchableOrder.add(pkg);
                        if (appNameMap != null && !appNameMap.containsKey(pkg)) {
                            CharSequence label = ri.loadLabel(pm);
                            appNameMap.put(pkg, label != null ? label.toString() : pkg);
                        }
                        if (thirdList != null && !thirdList.contains(pkg)) {
                            thirdList.add(pkg);
                        }
                    }
                }
            }

            // 3) 获取原厂默认应用列表
            Set<String> defaultSet = new HashSet<String>();
            List<String> defaultOrder = new java.util.ArrayList<String>();
            try {
                Class<?> pdmCls = Class.forName("com.ecarx.systemui.plugin.panel.PanelDataManager");
                Object dObj = pdmCls.getMethod("getDefaultAPPList").invoke(null);
                if (dObj instanceof List) {
                    for (Object item : (List<?>) dObj) {
                        if (item instanceof String && !TextUtils.isEmpty((String) item)) {
                            String p = ((String) item).trim();
                            if (defaultSet.add(p)) defaultOrder.add(p);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            // 4) 清洗旧列表（去重、去掉已在可见 Dock 上的、去掉已卸载的第三方包）
            List<String> merged = new java.util.ArrayList<String>();
            Set<String> seen = new HashSet<String>();
            for (String p : panelApps) {
                if (TextUtils.isEmpty(p) || isExcluded(p, null)) continue;
                if (onVisibleDock.contains(p) || seen.contains(p)) continue;
                if (!defaultSet.contains(p) && !installedSet.contains(p)) continue;
                seen.add(p);
                merged.add(p);
            }
            // 5) 补回未被可见 Dock 占用的原厂默认应用（如之前困在隐藏槽位里的）
            for (String p : defaultOrder) {
                if (isExcluded(p, null) || onVisibleDock.contains(p) || seen.contains(p)) continue;
                seen.add(p);
                merged.add(p);
            }
            // 6) 补入全部已安装可启动的第三方应用
            for (String p : launchableOrder) {
                if (onVisibleDock.contains(p) || seen.contains(p)) continue;
                seen.add(p);
                merged.add(p);
            }

            panelApps.clear();
            panelApps.addAll(merged);
        } catch (Throwable ignored) {
        }
    }

    /** 加载 Dock / 编辑面板图标：原厂内置图标沿用，第三方应用读取真实图标并做圆角裁剪。 */
    public static Drawable loadIconDrawable(Context ctx, int iconId, String pkg) {
        if (ctx == null) return null;
        if (iconId > 0) {
            try {
                return ctx.getDrawable(iconId);
            } catch (Throwable ignored) {
            }
        }
        if (TextUtils.isEmpty(pkg)) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            Drawable raw = null;
            try {
                android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, MATCH_DIRECT_BOOT_FLAGS);
                if (ai != null) raw = ai.loadIcon(pm);
            } catch (Throwable ignored) {
            }
            if (raw == null) {
                raw = pm.getApplicationIcon(pkg);
            }
            if (raw == null) return null;
            Bitmap out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Path clip = new Path();
            clip.addRoundRect(new RectF(0f, 0f, ICON_PX, ICON_PX), ICON_RADIUS, ICON_RADIUS, Path.Direction.CW);
            c.clipPath(clip);
            raw.setBounds(0, 0, ICON_PX, ICON_PX);
            raw.draw(c);
            return new BitmapDrawable(ctx.getResources(), out);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isEmulator() {
        try {
            String hw = Build.HARDWARE;
            if (hw != null && (hw.contains("ranchu") || hw.contains("goldfish"))) {
                return true;
            }
            String fp = Build.FINGERPRINT;
            if (fp != null && (fp.contains("generic") || fp.contains("emulator"))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 动态解析座椅加热/通风浮层的 X 坐标，替代原厂写死的 512/648/1192/1328，
     * 使重排后的浮层精准落在对应图标正上方。
     */
    public static int resolveAcPopupLeftMargin(String tag) {
        int fallback = 620;
        if (tag != null) {
            if (tag.contains("1")) fallback = 540;
            else if (tag.contains("2")) fallback = 660;
            else if (tag.contains("3")) fallback = 1180;
            else fallback = 1320;
        }
        try {
            ViewGroup navBar = sActiveNavBarRef.get();
            if (navBar == null) return fallback;
            int targetId = ID_DOCK_AC_1;
            if (tag != null) {
                if (tag.contains("4")) targetId = ID_DOCK_AC_4;
                else if (tag.contains("3")) targetId = ID_DOCK_AC_3;
                else if (tag.contains("2")) targetId = ID_DOCK_AC_2;
            }
            View v = navBar.findViewById(targetId);
            if (v != null && v.getWidth() > 0) {
                int[] loc = new int[2];
                v.getLocationOnScreen(loc);
                int centerX = loc[0] + v.getWidth() / 2;
                return Math.max(24, centerX - 100);
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /**
     * 修正 820A 编辑面板窗口高度为 screenHeight - navBarHeight，
     * 防止同 mBaseLayer=21000 下编辑面板向下延伸盖住底部 CarNavigationBar。
     */
    public static void adjustEditPanelLayoutParams(WindowManager.LayoutParams lp, Context ctx) {
        if (lp == null) return;
        try {
            ViewGroup navBar = sActiveNavBarRef.get();
            int navH = (navBar != null && navBar.getHeight() > 0) ? navBar.getHeight() : 136;
            int targetH = 0;
            if (navBar != null && navBar.getHeight() > 0) {
                int[] loc = new int[2];
                navBar.getLocationOnScreen(loc);
                if (loc[1] >= 400) {
                    targetH = loc[1];
                }
            }
            if (targetH <= 0) {
                int realH = 1080;
                if (ctx != null) {
                    android.view.WindowManager wm = (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm != null && wm.getDefaultDisplay() != null) {
                        android.graphics.Point pt = new android.graphics.Point();
                        wm.getDefaultDisplay().getRealSize(pt);
                        if (pt.y > 0) realH = pt.y;
                    }
                }
                targetH = Math.max(400, realH - navH);
            }
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            lp.height = targetH;
            lp.flags |= android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        } catch (Throwable ignored) {
        }
    }

    /** DockIconView.updateView() 末尾钩子：维持隐藏槽位与垂直居中样式。 */
    public static void onDockIconUpdated(View dockIconView) {
        if (dockIconView == null) return;
        try {
            int id = dockIconView.getId();
            if (isHiddenSlotId(id)) {
                if (dockIconView.getVisibility() != View.GONE) {
                    dockIconView.setVisibility(View.GONE);
                }
                return;
            }
            ViewGroup navBar = sActiveNavBarRef.get();
            int navH = (navBar != null && navBar.getHeight() > 0) ? navBar.getHeight() : 112;
            styleDockIconChildren(dockIconView, navH);
            if (navBar != null) {
                DockNavState state = getOrCreateState(navBar);
                boolean editingNow = isDockEditing(navBar);
                if (state.editing != editingNow) {
                    state.editing = editingNow;
                    applyNavBarState(navBar, state);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isHiddenSlotId(int id) {
        return id == ID_APP_PANE
                || id == ID_DOCK_APP_2
                || id == ID_DOCK_APP_3;
    }

    /** NavigationBarView.onFinishInflate() 末尾钩子。 */
    public static void onNavBarInflated(final ViewGroup navBar, Context uiCtx) {
        if (navBar == null) return;
        try {
            sActiveNavBarRef = new WeakReference<ViewGroup>(navBar);
            final DockNavState state = getOrCreateState(navBar);
            state.isNight = resolveNightMode(uiCtx, navBar.getContext());
            state.homeForeground = isLauncherTopOrUnknown(navBar.getContext());
            ensureCustomViews(navBar, state);
            if (state.layoutListener == null) {
                state.layoutListener = new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(
                            View v, int l, int t, int r, int b, int ol, int ot, int orr, int ob) {
                        int w = r - l;
                        int h = b - t;
                        if (w > 0 && h > 0 && (w != state.lastW || h != state.lastH)) {
                            state.lastW = w;
                            state.lastH = h;
                            navBar.post(new Runnable() {
                                @Override
                                public void run() {
                                    applyFlymeLayout(navBar, state);
                                }
                            });
                        }
                    }
                };
                navBar.addOnLayoutChangeListener(state.layoutListener);
            }
            applyFlymeLayout(navBar, state);
            applyNavBarState(navBar, state);
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onUIModeChanged() 末尾钩子。 */
    public static void onNavBarUiModeChanged(ViewGroup navBar, Context uiCtx) {
        if (navBar == null) return;
        try {
            sActiveNavBarRef = new WeakReference<ViewGroup>(navBar);
            DockNavState state = getOrCreateState(navBar);
            state.isNight = resolveNightMode(uiCtx, navBar.getContext());
            ensureCustomViews(navBar, state);
            applyFlymeLayout(navBar, state);
            applyNavBarState(navBar, state);
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onAttachedToWindow() 末尾钩子。 */
    public static void onNavBarAttached(final ViewGroup navBar) {
        if (navBar == null) return;
        try {
            sActiveNavBarRef = new WeakReference<ViewGroup>(navBar);
            final DockNavState state = getOrCreateState(navBar);
            state.homeForeground = isLauncherTopOrUnknown(navBar.getContext());
            applyFlymeLayout(navBar, state);
            applyNavBarState(navBar, state);
            if (state.receiver == null) {
                Context regCtx = navBar.getContext();
                if (regCtx.getApplicationContext() != null) {
                    regCtx = regCtx.getApplicationContext();
                }
                BroadcastReceiver rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null) return;
                        String act = intent.getAction();
                        if (ACTION_DOCK_BG_STATE.equals(act)) {
                            final boolean homeFg = intent.getBooleanExtra(EXTRA_HOME_FOREGROUND, true);
                            state.homeForeground = homeFg;
                            navBar.post(new Runnable() {
                                @Override
                                public void run() {
                                    applyNavBarState(navBar, state);
                                }
                            });
                        } else if (ACTION_DOCK_MEDIA_STATE.equals(act)) {
                            final String title = intent.getStringExtra(EXTRA_TITLE);
                            final String artist = intent.getStringExtra(EXTRA_ARTIST);
                            final boolean playing = intent.getBooleanExtra(EXTRA_PLAYING, false);
                            final String pkg = intent.getStringExtra(EXTRA_PKG);
                            final byte[] coverBytes = intent.getByteArrayExtra(EXTRA_COVER_JPG);
                            navBar.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (state.miniMedia != null) {
                                        state.miniMedia.updateMedia(title, artist, playing, pkg, coverBytes);
                                    }
                                }
                            });
                        }
                    }
                };
                IntentFilter filter = new IntentFilter();
                filter.addAction(ACTION_DOCK_BG_STATE);
                filter.addAction(ACTION_DOCK_MEDIA_STATE);
                regCtx.registerReceiver(rx, filter);
                state.receiver = rx;
                state.receiverCtx = regCtx;
            }
            // 向桌面请求一次当前媒体同步
            sendMediaAction(navBar.getContext(), "request_sync", null);
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onDetachedFromWindow() 末尾钩子。 */
    public static void onNavBarDetached(ViewGroup navBar) {
        if (navBar == null) return;
        try {
            DockNavState state;
            synchronized (sNavStates) {
                state = sNavStates.get(navBar);
            }
            if (state != null) {
                if (state.receiver != null && state.receiverCtx != null) {
                    try {
                        state.receiverCtx.unregisterReceiver(state.receiver);
                    } catch (Throwable ignored) {
                    }
                    state.receiver = null;
                    state.receiverCtx = null;
                }
                if (state.layoutListener != null) {
                    navBar.removeOnLayoutChangeListener(state.layoutListener);
                    state.layoutListener = null;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static DockNavState getOrCreateState(View navBar) {
        synchronized (sNavStates) {
            DockNavState state = sNavStates.get(navBar);
            if (state == null) {
                state = new DockNavState();
                sNavStates.put(navBar, state);
            }
            return state;
        }
    }

    private static void ensureCustomViews(ViewGroup navBar, DockNavState state) {
        Context ctx = navBar.getContext();
        // 1) 最左侧 [圆环 Home | 四宫格应用抽屉]
        View existingKeys = navBar.findViewWithTag(TAG_LEFT_KEYS);
        if (existingKeys instanceof DockLeftKeysView) {
            state.leftKeys = (DockLeftKeysView) existingKeys;
        } else {
            DockLeftKeysView keys = new DockLeftKeysView(ctx, navBar, state);
            keys.setTag(TAG_LEFT_KEYS);
            navBar.addView(keys);
            state.leftKeys = keys;
        }
        // 2) 抽屉右侧的迷你媒体小卡
        View existingMedia = navBar.findViewWithTag(TAG_MINI_MEDIA);
        if (existingMedia instanceof DockMiniMediaView) {
            state.miniMedia = (DockMiniMediaView) existingMedia;
        } else {
            DockMiniMediaView media = new DockMiniMediaView(ctx, navBar, state);
            media.setTag(TAG_MINI_MEDIA);
            navBar.addView(media);
            state.miniMedia = media;
        }
    }

    /**
     * 核心自适应排版引擎：完全接管 NavigationBarView 内部所有子 View，
     * 无论底栏实际高度为 96px / 112px / 136px 或不同屏幕宽度，全部按唯一水平中轴居中排布。
     */
    private static void applyFlymeLayout(ViewGroup navBar, DockNavState state) {
        int navW = navBar.getWidth();
        int navH = navBar.getHeight();
        if (navW <= 0) navW = navBar.getContext().getResources().getDisplayMetrics().widthPixels;
        if (navW <= 0) navW = 1920;
        if (navH <= 0) navH = 112;

        float wScale = Math.max(0.55f, Math.min(2.0f, navW / DESIGN_W));
        int iconBox = Math.max(72, Math.min(navH, Math.round(navH * 0.84f)));

        // 1) 隐藏不需要的冗余原厂槽位
        hideView(navBar.findViewById(ID_APP_PANE));
        hideView(navBar.findViewById(ID_DOCK_APP_2));
        hideView(navBar.findViewById(ID_DOCK_APP_3));

        // 2) 最左侧 [圆环 Home | 四宫格抽屉]
        if (state.leftKeys != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    Math.round(LEFT_KEYS_WIDTH * wScale), ViewGroup.LayoutParams.MATCH_PARENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_START);
            lp.setMarginStart(Math.round(LEFT_KEYS_START * wScale));
            state.leftKeys.setLayoutParams(lp);
            state.leftKeys.setTranslationY(0f);
        }

        // 3) 抽屉右侧的迷你媒体小卡
        if (state.miniMedia != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    Math.round(MEDIA_WIDTH * wScale), ViewGroup.LayoutParams.MATCH_PARENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_START);
            lp.setMarginStart(Math.round(MEDIA_START * wScale));
            state.miniMedia.setLayoutParams(lp);
            state.miniMedia.setTranslationY(0f);
        }

        // 4) 左右轻分割线（分别位于媒体小卡右侧、空调区与 360 之间，严格垂直居中）
        placeDividerLine(navBar, navBar.findViewById(ID_LEFT_LINE), DIVIDER_LEFT_X, wScale, navH, state.isNight);
        placeDividerLine(navBar, navBar.findViewById(ID_RIGHT_LINE), DIVIDER_RIGHT_X, wScale, navH, state.isNight);

        // 5) 中央空调手势区 view_ac（保留 HvacGestureResponseView 上滑/滑动手势）
        View viewAc = navBar.findViewById(ID_VIEW_AC);
        if (viewAc != null) {
            int acStart = Math.round(VIEW_AC_START * wScale);
            int acWidth = Math.round(VIEW_AC_WIDTH * wScale);
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    acWidth, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_START);
            lp.setMarginStart(acStart);
            viewAc.setLayoutParams(lp);
            viewAc.setTranslationY(0f);

            // 5a) 主驾座椅 dock_ac_1 & 内外循环 dock_ac_2
            placeCenteredDockSlot(
                    viewAc.findViewById(ID_DOCK_AC_1),
                    Math.round(AC1_REL_CENTER * wScale) - iconBox / 2,
                    iconBox,
                    navH);
            placeCenteredDockSlot(
                    viewAc.findViewById(ID_DOCK_AC_2),
                    Math.round(AC2_REL_CENTER * wScale) - iconBox / 2,
                    iconBox,
                    navH);

            // 5b) 吹风方向 dock_ac_3 & 副驾座椅 dock_ac_4
            placeCenteredDockSlot(
                    viewAc.findViewById(ID_DOCK_AC_3),
                    Math.round(AC3_REL_CENTER * wScale) - iconBox / 2,
                    iconBox,
                    navH);
            placeCenteredDockSlot(
                    viewAc.findViewById(ID_DOCK_AC_4),
                    Math.round(AC4_REL_CENTER * wScale) - iconBox / 2,
                    iconBox,
                    navH);

            // 5c) 中央温控与风量区 ac_container_center（拉宽防误触间距）
            View acCenter = viewAc.findViewById(ID_AC_CENTER);
            if (acCenter != null) {
                int centerW = Math.round(AC_CENTER_W * wScale);
                RelativeLayout.LayoutParams clp = new RelativeLayout.LayoutParams(
                        centerW, ViewGroup.LayoutParams.MATCH_PARENT);
                clp.addRule(RelativeLayout.CENTER_IN_PARENT);
                acCenter.setLayoutParams(clp);
                acCenter.setTranslationY(0f);
                layoutClimateCenterChildren(acCenter, wScale, navH);
            }
        }

        // 6) 右侧 360 + 快捷应用（dock_app_1 / dock_app_4 / dock_app_5）
        placeCenteredDockSlot(
                navBar.findViewById(ID_DOCK_APP_1),
                Math.round(APP1_CENTER * wScale) - iconBox / 2,
                iconBox,
                navH);
        placeCenteredDockSlot(
                navBar.findViewById(ID_DOCK_APP_4),
                Math.round(APP4_CENTER * wScale) - iconBox / 2,
                iconBox,
                navH);
        placeCenteredDockSlot(
                navBar.findViewById(ID_DOCK_APP_5),
                Math.round(APP5_CENTER * wScale) - iconBox / 2,
                iconBox,
                navH);
    }

    private static void placeDividerLine(
            ViewGroup navBar, View line, float designX, float wScale, int navH, boolean isNight) {
        if (line == null) return;
        ViewGroup parent = (ViewGroup) line.getParent();
        if (parent != null && parent != navBar) {
            parent.removeView(line);
            navBar.addView(line);
        }
        int lineH = Math.max(24, Math.round(navH * 0.34f));
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                Math.max(2, Math.round(1.5f * wScale)), lineH);
        lp.addRule(RelativeLayout.ALIGN_PARENT_START);
        lp.addRule(RelativeLayout.CENTER_VERTICAL);
        lp.setMarginStart(Math.round(designX * wScale));
        line.setLayoutParams(lp);
        line.setTranslationY(0f);
        line.setVisibility(View.VISIBLE);
        line.setBackgroundColor(isNight ? NIGHT_DIVIDER_COLOR : DAY_DIVIDER_COLOR);
    }

    private static void layoutClimateCenterChildren(View acCenter, float wScale, int navH) {
        int tempW = Math.max(82, Math.round(104f * wScale));
        int tempH = Math.max(64, Math.min(navH, Math.round(navH * 0.80f)));
        int fanBox = Math.max(60, Math.min(navH, Math.round(navH * 0.68f)));
        // 主驾温度 ↔ 风量 ↔ 副驾温度 留足防误触间距（中心距 ~146px）
        int gapFromFan = Math.max(46, Math.round(58f * wScale));

        View centerView = acCenter.findViewById(ID_CENTER_VIEW);
        if (centerView != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(fanBox, fanBox);
            lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            centerView.setLayoutParams(lp);
            centerView.setTranslationY(0f);
        }
        View fanLevel = acCenter.findViewById(ID_FAN_LEVEL);
        if (fanLevel != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            fanLevel.setLayoutParams(lp);
            fanLevel.setTranslationY(0f);
        }
        View tempLeft = acCenter.findViewById(ID_TEMP_LEFT);
        if (tempLeft != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(tempW, tempH);
            lp.addRule(RelativeLayout.CENTER_VERTICAL);
            lp.addRule(RelativeLayout.START_OF, ID_CENTER_VIEW);
            lp.setMarginEnd(gapFromFan);
            tempLeft.setLayoutParams(lp);
            tempLeft.setTranslationY(0f);
        }
        View tempRight = acCenter.findViewById(ID_TEMP_RIGHT);
        if (tempRight != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(tempW, tempH);
            lp.addRule(RelativeLayout.CENTER_VERTICAL);
            lp.addRule(RelativeLayout.END_OF, ID_CENTER_VIEW);
            lp.setMarginStart(gapFromFan);
            tempRight.setLayoutParams(lp);
            tempRight.setTranslationY(0f);
        }
    }

    private static void placeCenteredDockSlot(View slot, int marginStart, int boxSize, int navH) {
        if (slot == null) return;
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(boxSize, boxSize);
        lp.addRule(RelativeLayout.ALIGN_PARENT_START);
        lp.addRule(RelativeLayout.CENTER_VERTICAL);
        lp.setMarginStart(Math.max(0, marginStart));
        slot.setLayoutParams(lp);
        slot.setTranslationY(0f);
        styleDockIconChildren(slot, navH);
    }

    /** 重置 DockIconView 内部子控件为严格居中（移除原厂 alignParentBottom 导致的 20px 垂直偏移）。 */
    private static void styleDockIconChildren(View dockIcon, int navH) {
        int imgSize = Math.max(54, Math.min(76, Math.round(navH * 0.62f)));
        View imgIcon = dockIcon.findViewById(ID_IMG_ICON);
        if (imgIcon != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(imgSize, imgSize);
            lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            imgIcon.setLayoutParams(lp);
        }
        View imgAuto = dockIcon.findViewById(ID_IMG_AUTO);
        if (imgAuto != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(imgSize, imgSize);
            lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            imgAuto.setLayoutParams(lp);
        }
        View tvDefault = dockIcon.findViewById(ID_TV_DEFAULT);
        if (tvDefault != null) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(imgSize, imgSize);
            lp.addRule(RelativeLayout.CENTER_IN_PARENT);
            tvDefault.setLayoutParams(lp);
        }
        View imgDel = dockIcon.findViewById(ID_IMG_DELETE);
        if (imgDel != null) {
            int delSize = Math.max(26, Math.round(navH * 0.28f));
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(delSize, delSize);
            lp.addRule(RelativeLayout.ALIGN_PARENT_END);
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            imgDel.setLayoutParams(lp);
        }
    }

    private static void hideView(View v) {
        if (v != null && v.getVisibility() != View.GONE) {
            v.setVisibility(View.GONE);
        }
    }

    private static void applyNavBarState(ViewGroup navBar, DockNavState state) {
        if (state.bgDrawable == null) {
            state.bgDrawable = new DockBgDrawable();
        }
        state.bgDrawable.update(state.homeForeground, state.isNight, state.editing);
        navBar.setBackground(state.bgDrawable);

        View leftLine = navBar.findViewById(ID_LEFT_LINE);
        if (leftLine != null) {
            leftLine.setBackgroundColor(state.isNight ? NIGHT_DIVIDER_COLOR : DAY_DIVIDER_COLOR);
        }
        View rightLine = navBar.findViewById(ID_RIGHT_LINE);
        if (rightLine != null) {
            rightLine.setBackgroundColor(state.isNight ? NIGHT_DIVIDER_COLOR : DAY_DIVIDER_COLOR);
        }
        if (state.leftKeys != null) {
            state.leftKeys.setNightMode(state.isNight);
        }
        if (state.miniMedia != null) {
            state.miniMedia.setNightMode(state.isNight);
        }
    }

    private static boolean resolveNightMode(Context uiCtx, Context fallbackCtx) {
        Context c = (uiCtx != null) ? uiCtx : fallbackCtx;
        if (c != null) {
            try {
                int nightMask = c.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
                if (nightMask == Configuration.UI_MODE_NIGHT_YES) return true;
                if (nightMask == Configuration.UI_MODE_NIGHT_NO) return false;
            } catch (Throwable ignored) {
            }
            try {
                int sec = Settings.Secure.getInt(c.getContentResolver(), "ui_night_mode", -1);
                if (sec == 1) return false;
                if (sec == 2) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static boolean isLauncherTopOrUnknown(Context ctx) {
        if (ctx == null) return true;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return true;
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty()) return true;
            ActivityManager.RunningTaskInfo top = tasks.get(0);
            if (top == null || top.topActivity == null) return true;
            String pkg = top.topActivity.getPackageName();
            String cls = top.topActivity.getClassName();
            if ("ecarx.launcher3".equals(pkg)) {
                return cls == null || !cls.endsWith("AppPane");
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isDockEditing(ViewGroup navBar) {
        if (navBar == null) return false;
        try {
            Field f = navBar.getClass().getDeclaredField("dockIconManager");
            f.setAccessible(true);
            Object mgr = f.get(navBar);
            if (mgr == null) return false;
            Method m = mgr.getClass().getMethod("isEditing");
            return Boolean.TRUE.equals(m.invoke(mgr));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void closeHvacSafely(Context ctx) {
        if (ctx == null) return;
        try {
            Class<?> cls = Class.forName("com.ecarx.systemui.plugin.navigationbar.DockFunctionUtils");
            Method getInst = cls.getMethod("getInstance", Context.class);
            Object inst = getInst.invoke(null, ctx);
            if (inst != null) {
                Method close = cls.getMethod("closeHvac", boolean.class);
                close.invoke(inst, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void dispatchHomeClick(ViewGroup navBar) {
        if (navBar == null || isDockEditing(navBar)) return;
        Context ctx = navBar.getContext();
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_HOME);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            intent.putExtra(EXTRA_CARDESK_DOCK_HOME, true);
            Bundle opts = makeDefaultDisplayOptions();
            if (opts != null) ctx.startActivity(intent, opts);
            else ctx.startActivity(intent);
            closeHvacSafely(ctx);
        } catch (Throwable ignored) {
        }
    }

    private static void dispatchDrawerClick(ViewGroup navBar) {
        if (navBar == null || isDockEditing(navBar)) return;
        try {
            View appPane = navBar.findViewById(ID_APP_PANE);
            if (appPane != null && appPane.performClick()) return;
        } catch (Throwable ignored) {
        }
        Context ctx = navBar.getContext();
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName("ecarx.launcher3", "ecarx.launcher3.AppPane"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Bundle opts = makeDefaultDisplayOptions();
            if (opts != null) ctx.startActivity(intent, opts);
            else ctx.startActivity(intent);
            closeHvacSafely(ctx);
        } catch (Throwable ignored) {
        }
    }

    private static Bundle makeDefaultDisplayOptions() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return ActivityOptions.makeBasic()
                        .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                        .toBundle();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void sendMediaAction(Context ctx, String cmd, String pkg) {
        if (ctx == null || TextUtils.isEmpty(cmd)) return;
        try {
            Intent intent = new Intent(ACTION_DOCK_MEDIA_ACTION);
            intent.putExtra(EXTRA_CMD, cmd);
            if (!TextUtils.isEmpty(pkg)) {
                intent.putExtra(EXTRA_PKG, pkg);
            }
            intent.addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY | Intent.FLAG_RECEIVER_FOREGROUND);
            try {
                Field f = UserHandle.class.getField("ALL");
                UserHandle all = (UserHandle) f.get(null);
                Method m = ctx.getClass().getMethod("sendBroadcastAsUser", Intent.class, UserHandle.class);
                m.invoke(ctx, intent, all);
                return;
            } catch (Throwable ignored) {
            }
            ctx.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    private static void dispatchFallbackMediaKey(Context ctx) {
        if (ctx == null) return;
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
        } catch (Throwable ignored) {
        }
    }

    /** 调节主驾或副驾空调温度（直接调用原厂 FanIconView 持有的 HvacController）。 */
    private static void stepClimateTemp(ViewGroup acCenter, boolean isDriver, int deltaSteps) {
        if (acCenter == null || deltaSteps == 0) return;
        try {
            Field f = acCenter.getClass().getDeclaredField("mHvacController");
            f.setAccessible(true);
            Object hc = f.get(acCenter);
            if (hc == null) return;
            Class<?> cls = hc.getClass();
            float minT = 16.0f;
            float maxT = 32.0f;
            float step = 0.5f;
            try {
                float vMin = ((Float) cls.getMethod("getTempMinValue").invoke(hc)).floatValue();
                float vMax = ((Float) cls.getMethod("getTempMaxValue").invoke(hc)).floatValue();
                float vStep = ((Float) cls.getMethod("getTempStepingValue").invoke(hc)).floatValue();
                if (vMin > 10f && vMin < 25f) minT = vMin;
                if (vMax > 24f && vMax < 40f) maxT = vMax;
                if (vStep >= 0.5f && vStep <= 2.0f) step = vStep;
            } catch (Throwable ignored) {
            }
            Method getter = cls.getMethod(isDriver ? "getDriverTemp" : "getPassengerTemp");
            Method setter = cls.getMethod(isDriver ? "setDriverTemp" : "setPassengerTemp", float.class);
            float cur = ((Float) getter.invoke(hc)).floatValue();
            if (cur < minT || cur > maxT) cur = 22.0f;
            float next = Math.max(minT, Math.min(maxT, cur + step * deltaSteps));
            next = Math.round(next * 2f) / 2f;
            setter.invoke(hc, Float.valueOf(next));
        } catch (Throwable ignored) {
        }
    }

    /** 底栏背景 Drawable：桌面在前台全透明；应用在前台渲染日夜磨砂底色 + 顶部 1px 发丝线。 */
    private static final class DockBgDrawable extends Drawable {
        private final Paint fillPaint = new Paint();
        private final Paint linePaint = new Paint();
        private boolean homeForeground = true;
        private boolean night = false;
        private boolean editing = false;

        void update(boolean homeFg, boolean isNight, boolean isEditing) {
            if (this.homeForeground != homeFg || this.night != isNight || this.editing != isEditing) {
                this.homeForeground = homeFg;
                this.night = isNight;
                this.editing = isEditing;
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (homeForeground && !editing) return;
            Rect b = getBounds();
            if (b.isEmpty()) return;
            if (editing) {
                fillPaint.setColor(night ? 0xFF0E1117 : 0xFFF3F6FA);
            } else {
                fillPaint.setColor(night ? NIGHT_APP_BG_COLOR : DAY_APP_BG_COLOR);
            }
            canvas.drawRect(b, fillPaint);
            linePaint.setColor(night ? NIGHT_HAIRLINE_COLOR : DAY_HAIRLINE_COLOR);
            canvas.drawRect(b.left, b.top, b.right, b.top + 1, linePaint);
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 最左侧按键组：[极简圆环 Home | 四宫格应用抽屉]，严格垂直居中。 */
    private static final class DockLeftKeysView extends View {
        private static final int SLOT_NONE = 0;
        private static final int SLOT_HOME = 1;
        private static final int SLOT_DRAWER = 2;

        private final ViewGroup navBar;
        private final DockNavState state;
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rectTmp = new RectF();
        private final Runnable longPressRunnable;
        private boolean nightMode;
        private int pressedSlot = SLOT_NONE;
        private boolean longPressed = false;

        DockLeftKeysView(Context ctx, final ViewGroup navBar, DockNavState state) {
            super(ctx);
            this.navBar = navBar;
            this.state = state;
            this.nightMode = state.isNight;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            setClickable(true);
            setLongClickable(true);
            longPressRunnable = new Runnable() {
                @Override
                public void run() {
                    if (pressedSlot != SLOT_NONE) {
                        longPressed = true;
                        pressedSlot = SLOT_NONE;
                        invalidate();
                        try {
                            navBar.performLongClick();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
        }

        void setNightMode(boolean night) {
            if (this.nightMode != night) {
                this.nightMode = night;
                invalidate();
            }
        }

        private int hitSlot(float x, float y) {
            float h = getHeight();
            float w = getWidth();
            if (y < 0f || y > h || w <= 0f) return SLOT_NONE;
            float splitX = w * ((SPLIT_KEYS_DESIGN - LEFT_KEYS_START) / LEFT_KEYS_WIDTH);
            if (x >= 0f && x <= splitX) return SLOT_HOME;
            if (x > splitX && x <= w) return SLOT_DRAWER;
            return SLOT_NONE;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int slot = hitSlot(event.getX(), event.getY());
                    if (slot == SLOT_NONE) return false;
                    pressedSlot = slot;
                    longPressed = false;
                    invalidate();
                    removeCallbacks(longPressRunnable);
                    postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout());
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (longPressed) return true;
                    int slot = hitSlot(event.getX(), event.getY());
                    if (slot != pressedSlot) {
                        pressedSlot = slot;
                        removeCallbacks(longPressRunnable);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    removeCallbacks(longPressRunnable);
                    int active = pressedSlot;
                    boolean wasLong = longPressed;
                    pressedSlot = SLOT_NONE;
                    longPressed = false;
                    invalidate();
                    if (!wasLong && active != SLOT_NONE && hitSlot(event.getX(), event.getY()) == active) {
                        playSoundEffect(SoundEffectConstants.CLICK);
                        if (active == SLOT_HOME) dispatchHomeClick(navBar);
                        else if (active == SLOT_DRAWER) dispatchDrawerClick(navBar);
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: {
                    removeCallbacks(longPressRunnable);
                    pressedSlot = SLOT_NONE;
                    longPressed = false;
                    invalidate();
                    return true;
                }
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            int baseColor = nightMode ? NIGHT_ICON_COLOR : DAY_ICON_COLOR;
            float scale = Math.max(0.75f, Math.min(1.25f, h / 112f));
            float cy = h * 0.5f;
            float homeCx = w * ((HOME_CENTER_DESIGN - LEFT_KEYS_START) / LEFT_KEYS_WIDTH);
            float drawerCx = w * ((DRAWER_CENTER_DESIGN - LEFT_KEYS_START) / LEFT_KEYS_WIDTH);

            // 1) Flyme Auto 极简圆环 Home 键
            drawCircleHome(canvas, homeCx, cy, 38f * scale, scale, baseColor, pressedSlot == SLOT_HOME);
            // 2) Flyme Auto 极简四宫格应用抽屉键
            drawGridDrawer(canvas, drawerCx, cy, 36f * scale, scale, baseColor, pressedSlot == SLOT_DRAWER);
        }

        private void applyStroke(int baseColor, boolean pressed, float width) {
            float alphaMul = pressed ? 0.52f : 1.0f;
            int a = Math.max(0, Math.min(255, Math.round(((baseColor >>> 24) & 0xFF) * alphaMul)));
            strokePaint.setColor((a << 24) | (baseColor & 0x00FFFFFF));
            strokePaint.setStrokeWidth(width);
        }

        private void drawCircleHome(
                Canvas canvas, float cx, float cy, float size, float scale, int baseColor, boolean pressed) {
            applyStroke(baseColor, pressed, 3.6f * scale);
            canvas.save();
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy);
            canvas.drawCircle(cx, cy, size * 0.44f, strokePaint);
            canvas.restore();
        }

        private void drawGridDrawer(
                Canvas canvas, float cx, float cy, float size, float scale, int baseColor, boolean pressed) {
            applyStroke(baseColor, pressed, 3.1f * scale);
            float half = size * 0.5f;
            float gap = 6.0f * scale;
            float cell = (size - gap) * 0.5f - 1.0f * scale;
            float corner = 3.8f * scale;

            canvas.save();
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy);
            float l0 = cx - half + 1.0f * scale;
            float t0 = cy - half + 1.0f * scale;
            float l1 = cx + gap * 0.5f;
            float t1 = cy + gap * 0.5f;
            rectTmp.set(l0, t0, l0 + cell, t0 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(l1, t0, l1 + cell, t0 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(l0, t1, l0 + cell, t1 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(l1, t1, l1 + cell, t1 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            canvas.restore();
        }
    }

    /** Flyme Auto 迷你媒体小卡：[圆角封面] [歌名 / 歌手] [播放/暂停]，位于抽屉键与轻分割线之间。 */
    private static final class DockMiniMediaView extends View {
        private static final int HIT_NONE = 0;
        private static final int HIT_OPEN = 1;
        private static final int HIT_PLAY = 2;

        private final ViewGroup navBar;
        private final DockNavState state;
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint shapePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint artistPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final Path playPath = new Path();
        private final RectF coverRect = new RectF();
        private final Rect srcRect = new Rect();

        private boolean nightMode;
        private String title = "\u5a92\u4f53\u4e2d\u5fc3"; // 媒体中心
        private String artist = "\u70b9\u51fb\u64ad\u653e"; // 点击播放
        private boolean playing = false;
        private String pkg = "";
        private Bitmap coverBitmap = null;
        private int pressedHit = HIT_NONE;

        DockMiniMediaView(Context ctx, ViewGroup navBar, DockNavState state) {
            super(ctx);
            this.navBar = navBar;
            this.state = state;
            this.nightMode = state.isNight;
            titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            artistPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            setClickable(true);
        }

        void setNightMode(boolean night) {
            if (this.nightMode != night) {
                this.nightMode = night;
                invalidate();
            }
        }

        void updateMedia(String newTitle, String newArtist, boolean isPlaying, String newPkg, byte[] coverJpg) {
            boolean titleChanged = !TextUtils.isEmpty(newTitle) && !newTitle.equals(this.title);
            if (!TextUtils.isEmpty(newTitle)) {
                this.title = newTitle;
                this.artist = !TextUtils.isEmpty(newArtist) ? newArtist : "\u6b63\u5728\u64ad\u653e";
            } else {
                this.title = "\u5a92\u4f53\u4e2d\u5fc3";
                this.artist = "\u70b9\u51fb\u64ad\u653e";
            }
            this.playing = isPlaying;
            this.pkg = (newPkg != null) ? newPkg : "";
            if (coverJpg != null && coverJpg.length > 0) {
                try {
                    Bitmap decoded = BitmapFactory.decodeByteArray(coverJpg, 0, coverJpg.length);
                    if (decoded != null) {
                        Bitmap old = this.coverBitmap;
                        this.coverBitmap = decoded;
                        if (old != null && old != decoded && !old.isRecycled()) {
                            old.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                }
            } else if (titleChanged || TextUtils.isEmpty(newTitle)) {
                Bitmap old = this.coverBitmap;
                this.coverBitmap = null;
                if (old != null && !old.isRecycled()) {
                    old.recycle();
                }
            }
            invalidate();
        }

        private int hitZone(float x, float y) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f || y < 0f || y > h || x < 0f || x > w) return HIT_NONE;
            float playZoneStart = w - Math.max(58f, h * 0.62f);
            return (x >= playZoneStart) ? HIT_PLAY : HIT_OPEN;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int hit = hitZone(event.getX(), event.getY());
                    if (hit == HIT_NONE) return false;
                    pressedHit = hit;
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    int active = pressedHit;
                    pressedHit = HIT_NONE;
                    invalidate();
                    if (active != HIT_NONE && hitZone(event.getX(), event.getY()) == active && !isDockEditing(navBar)) {
                        playSoundEffect(SoundEffectConstants.CLICK);
                        if (active == HIT_PLAY) {
                            playing = !playing;
                            invalidate();
                            sendMediaAction(getContext(), "toggle_play", pkg);
                            if (TextUtils.isEmpty(pkg)) {
                                dispatchFallbackMediaKey(getContext());
                            }
                        } else {
                            sendMediaAction(getContext(), "open_app", pkg);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: {
                    pressedHit = HIT_NONE;
                    invalidate();
                    return true;
                }
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float scale = Math.max(0.75f, Math.min(1.22f, h / 112f));
            float cy = h * 0.5f;
            float coverSize = Math.max(44f, Math.min(58f, h * 0.50f));
            float coverLeft = 8f * scale;
            float coverTop = cy - coverSize * 0.5f;
            float coverRadius = 11f * scale;

            int primary = nightMode ? NIGHT_ICON_COLOR : DAY_ICON_COLOR;
            int secondary = nightMode ? NIGHT_SUB_COLOR : DAY_SUB_COLOR;

            // 1) 圆角封面（无封面时绘制极简磨砂底 + 音符）
            coverRect.set(coverLeft, coverTop, coverLeft + coverSize, coverTop + coverSize);
            canvas.save();
            if (pressedHit == HIT_OPEN) {
                canvas.scale(0.96f, 0.96f, coverRect.centerX(), coverRect.centerY());
            }
            if (coverBitmap != null && !coverBitmap.isRecycled()) {
                clipPath.reset();
                clipPath.addRoundRect(coverRect, coverRadius, coverRadius, Path.Direction.CW);
                canvas.clipPath(clipPath);
                srcRect.set(0, 0, coverBitmap.getWidth(), coverBitmap.getHeight());
                canvas.drawBitmap(coverBitmap, srcRect, coverRect, bmpPaint);
            } else {
                shapePaint.setStyle(Paint.Style.FILL);
                shapePaint.setColor(nightMode ? 0x26FFFFFF : 0x1614181F);
                canvas.drawRoundRect(coverRect, coverRadius, coverRadius, shapePaint);
                // 极简音符
                float nx = coverRect.centerX();
                float ny = coverRect.centerY();
                shapePaint.setColor(primary);
                canvas.drawCircle(nx - 4f * scale, ny + 6f * scale, 4.2f * scale, shapePaint);
                shapePaint.setStyle(Paint.Style.STROKE);
                shapePaint.setStrokeWidth(2.6f * scale);
                shapePaint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(nx + 0.2f * scale, ny + 5f * scale, nx + 0.2f * scale, ny - 8f * scale, shapePaint);
                canvas.drawLine(nx + 0.2f * scale, ny - 8f * scale, nx + 7.5f * scale, ny - 5.5f * scale, shapePaint);
            }
            canvas.restore();

            // 2) 歌名 + 歌手双行文字（严格围绕 cy 居中）
            float playZoneW = Math.max(54f, h * 0.58f);
            float textLeft = coverRect.right + 14f * scale;
            float textRight = w - playZoneW - 6f * scale;
            float availW = Math.max(20f, textRight - textLeft);

            titlePaint.setColor(primary);
            titlePaint.setTextSize(21f * scale);
            artistPaint.setColor(secondary);
            artistPaint.setTextSize(15.5f * scale);

            CharSequence drawTitle = TextUtils.ellipsize(title, titlePaint, availW, TextUtils.TruncateAt.END);
            CharSequence drawArtist = TextUtils.ellipsize(artist, artistPaint, availW, TextUtils.TruncateAt.END);

            Paint.FontMetrics tfm = titlePaint.getFontMetrics();
            Paint.FontMetrics afm = artistPaint.getFontMetrics();
            float titleH = tfm.descent - tfm.ascent;
            float artistH = afm.descent - afm.ascent;
            float lineGap = 3.5f * scale;
            float blockTop = cy - (titleH + artistH + lineGap) * 0.5f;
            float titleBase = blockTop - tfm.ascent;
            float artistBase = blockTop + titleH + lineGap - afm.ascent;

            canvas.drawText(drawTitle, 0, drawTitle.length(), textLeft, titleBase, titlePaint);
            canvas.drawText(drawArtist, 0, drawArtist.length(), textLeft, artistBase, artistPaint);

            // 3) 右侧播放/暂停键（|| / ▶）
            float playCx = w - playZoneW * 0.48f;
            float alphaMul = (pressedHit == HIT_PLAY) ? 0.52f : 1.0f;
            int a = Math.max(0, Math.min(255, Math.round(((primary >>> 24) & 0xFF) * alphaMul)));
            int btnColor = (a << 24) | (primary & 0x00FFFFFF);

            canvas.save();
            if (pressedHit == HIT_PLAY) canvas.scale(0.90f, 0.90f, playCx, cy);
            if (playing) {
                shapePaint.setStyle(Paint.Style.STROKE);
                shapePaint.setStrokeCap(Paint.Cap.ROUND);
                shapePaint.setStrokeWidth(3.6f * scale);
                shapePaint.setColor(btnColor);
                float barHalfH = 11.5f * scale;
                float barDx = 6.2f * scale;
                canvas.drawLine(playCx - barDx, cy - barHalfH, playCx - barDx, cy + barHalfH, shapePaint);
                canvas.drawLine(playCx + barDx, cy - barHalfH, playCx + barDx, cy + barHalfH, shapePaint);
            } else {
                shapePaint.setStyle(Paint.Style.FILL);
                shapePaint.setColor(btnColor);
                float r = 12f * scale;
                playPath.reset();
                playPath.moveTo(playCx - r * 0.55f, cy - r * 0.92f);
                playPath.lineTo(playCx + r * 0.95f, cy);
                playPath.lineTo(playCx - r * 0.55f, cy + r * 0.92f);
                playPath.close();
                canvas.drawPath(playPath, shapePaint);
            }
            canvas.restore();
        }
    }

    /**
     * 挂载于 ac_container_center 内的 Flyme Auto 温控步进叠加层：
     * 在主驾/副驾温度数字两侧绘制极简 `<` 和 `>` 箭头，点击直接 ±0.5°C 调温；
     * 点击温度数字或中间风量图标时返回 false 透传给原厂 FanIconView 拉起空调页。
     */
    private static final class TempStepperOverlay extends View {
        private static final int HIT_NONE = 0;
        private static final int HIT_L_MINUS = 1;
        private static final int HIT_L_PLUS = 2;
        private static final int HIT_R_MINUS = 3;
        private static final int HIT_R_PLUS = 4;

        private final ViewGroup acCenter;
        private final DockNavState state;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path chevronPath = new Path();
        private boolean nightMode;
        private int pressedHit = HIT_NONE;

        TempStepperOverlay(Context ctx, ViewGroup acCenter, DockNavState state) {
            super(ctx);
            this.acCenter = acCenter;
            this.state = state;
            this.nightMode = state.isNight;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setNightMode(boolean night) {
            if (this.nightMode != night) {
                this.nightMode = night;
                invalidate();
            }
        }

        private int hitChevron(float x, float y) {
            float h = getHeight();
            if (y < 0f || y > h) return HIT_NONE;
            float scale = Math.max(0.75f, Math.min(1.20f, h / 112f));
            float hitHalfW = Math.max(22f, h * 0.24f);
            View tl = acCenter.findViewById(ID_TEMP_LEFT);
            if (tl != null && tl.getVisibility() == View.VISIBLE && tl.getWidth() > 0) {
                float lmX = tl.getLeft() - 6f * scale;
                float lpX = tl.getRight() + 16f * scale;
                if (Math.abs(x - lmX) <= hitHalfW) return HIT_L_MINUS;
                if (Math.abs(x - lpX) <= hitHalfW) return HIT_L_PLUS;
            }
            View tr = acCenter.findViewById(ID_TEMP_RIGHT);
            if (tr != null && tr.getVisibility() == View.VISIBLE && tr.getWidth() > 0) {
                float rmX = tr.getLeft() - 6f * scale;
                float rpX = tr.getRight() + 16f * scale;
                if (Math.abs(x - rmX) <= hitHalfW) return HIT_R_MINUS;
                if (Math.abs(x - rpX) <= hitHalfW) return HIT_R_PLUS;
            }
            return HIT_NONE;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int hit = hitChevron(event.getX(), event.getY());
                    if (hit == HIT_NONE) return false;
                    pressedHit = hit;
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    int active = pressedHit;
                    pressedHit = HIT_NONE;
                    invalidate();
                    if (active != HIT_NONE && hitChevron(event.getX(), event.getY()) == active) {
                        playSoundEffect(SoundEffectConstants.CLICK);
                        if (active == HIT_L_MINUS) stepClimateTemp(acCenter, true, -1);
                        else if (active == HIT_L_PLUS) stepClimateTemp(acCenter, true, +1);
                        else if (active == HIT_R_MINUS) stepClimateTemp(acCenter, false, -1);
                        else if (active == HIT_R_PLUS) stepClimateTemp(acCenter, false, +1);
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: {
                    pressedHit = HIT_NONE;
                    invalidate();
                    return true;
                }
                default:
                    return false;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            if (h <= 0f) return;
            float scale = Math.max(0.75f, Math.min(1.20f, h / 112f));
            float cy = h * 0.5f;
            int baseColor = nightMode ? NIGHT_SUB_COLOR : DAY_SUB_COLOR;
            paint.setStrokeWidth(2.6f * scale);

            View tl = acCenter.findViewById(ID_TEMP_LEFT);
            if (tl != null && tl.getVisibility() == View.VISIBLE && tl.getWidth() > 0) {
                drawChevron(canvas, tl.getLeft() - 6f * scale, cy, true, scale, baseColor, pressedHit == HIT_L_MINUS);
                drawChevron(canvas, tl.getRight() + 16f * scale, cy, false, scale, baseColor, pressedHit == HIT_L_PLUS);
            }
            View tr = acCenter.findViewById(ID_TEMP_RIGHT);
            if (tr != null && tr.getVisibility() == View.VISIBLE && tr.getWidth() > 0) {
                drawChevron(canvas, tr.getLeft() - 6f * scale, cy, true, scale, baseColor, pressedHit == HIT_R_MINUS);
                drawChevron(canvas, tr.getRight() + 16f * scale, cy, false, scale, baseColor, pressedHit == HIT_R_PLUS);
            }
        }

        private void drawChevron(
                Canvas canvas, float cx, float cy, boolean left, float scale, int baseColor, boolean pressed) {
            int a = pressed ? 0xFF : ((baseColor >>> 24) & 0xFF);
            paint.setColor((a << 24) | (baseColor & 0x00FFFFFF));
            float dx = 4.6f * scale;
            float dy = 8.0f * scale;
            chevronPath.reset();
            if (left) {
                chevronPath.moveTo(cx + dx, cy - dy);
                chevronPath.lineTo(cx - dx, cy);
                chevronPath.lineTo(cx + dx, cy + dy);
            } else {
                chevronPath.moveTo(cx - dx, cy - dy);
                chevronPath.lineTo(cx + dx, cy);
                chevronPath.lineTo(cx - dx, cy + dy);
            }
            canvas.drawPath(chevronPath, paint);
        }
    }
}
JAVAEOF

javac -source 8 -target 8 -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$WORK/java/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.java"
CLASS_FILES=()
while IFS= read -r f; do
  CLASS_FILES+=("$f")
done < <(find "$WORK/classes" -name '*.class' | sort)
"$BUILD_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$WORK/dex" "${CLASS_FILES[@]}"
[[ -f "$WORK/dex/classes.dex" ]] || { echo "ERROR: d8 failed" >&2; exit 1; }

echo "==> [2/5] Decoding stock XCSystemUIPlugin.apk (smali only, preserving OEM resources)..."
apktool d -r -f "$BASE_APK" -o "$WORK/dec" >/dev/null

echo "==> [3/5] Patching PanelDataManager, PanelItemHolder, DockIconView, DockFunctionUtils, NavigationBarView..."
python3 - "$WORK/dec" <<'PYEOF'
import os, re, sys

dec = sys.argv[1]

# 1) PanelDataManager.smali
pdm_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/panel/PanelDataManager.smali")
pdm = open(pdm_path, "r", encoding="utf-8").read()

anchor_cond4 = """    .line 203
    :cond_4
    sget-object v0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->TAG:Ljava/lang/String;"""
assert anchor_cond4 in pdm, "Anchor :cond_4 not found in PanelDataManager.smali"
inject_cond4 = """    .line 203
    :cond_4
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mInstallThirdAppPackage:Ljava/util/List;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->appPackageNameMap:Ljava/util/HashMap;

    sget-object v3, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->APP_PACKAGE_ARRAY:[Ljava/lang/String;

    invoke-static {v0, v1, v2, v3}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->populateThirdPartyApps(Landroid/content/Context;Ljava/util/List;Ljava/util/HashMap;[Ljava/lang/String;)V

    sget-object v0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->TAG:Ljava/lang/String;"""
pdm = pdm.replace(anchor_cond4, inject_cond4, 1)

m_inst = re.search(
    r"\.method public isInstalledThirdApp\(Ljava/lang/String;\)Z.*?\.end method",
    pdm,
    flags=re.S,
)
assert m_inst, "isInstalledThirdApp method not found in PanelDataManager.smali"
new_inst = """.method public isInstalledThirdApp(Ljava/lang/String;)Z
    .locals 3

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mInstallThirdAppPackage:Ljava/util/List;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->appPackageNameMap:Ljava/util/HashMap;

    invoke-static {v0, v1, v2, p1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isInstalledThirdAppFixed(Landroid/content/Context;Ljava/util/List;Ljava/util/HashMap;Ljava/lang/String;)Z

    move-result v0

    return v0
.end method"""
pdm = pdm[:m_inst.start()] + new_inst + pdm[m_inst.end():]

m_support = re.search(
    r"\.method public isSupportThirdApp\(Ljava/lang/String;\)Z.*?\.end method",
    pdm,
    flags=re.S,
)
assert m_support, "isSupportThirdApp method not found in PanelDataManager.smali"
new_support = """.method public isSupportThirdApp(Ljava/lang/String;)Z
    .locals 2

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    sget-object v1, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->APP_PACKAGE_ARRAY:[Ljava/lang/String;

    invoke-static {v0, p1, v1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isSupportedThirdApp(Landroid/content/Context;Ljava/lang/String;[Ljava/lang/String;)Z

    move-result v0

    return v0
.end method"""
pdm = pdm[:m_support.start()] + new_support + pdm[m_support.end():]

m_avm = re.search(
    r"\.method public isAvmSupport\(\)Z.*?\.end method",
    pdm,
    flags=re.S,
)
assert m_avm, "isAvmSupport method not found in PanelDataManager.smali"
new_avm = """.method public isAvmSupport()Z
    .locals 1

    invoke-static {}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z

    move-result v0

    if-eqz v0, :cond_real_avm

    const/4 v0, 0x1

    return v0

    :cond_real_avm
    iget-boolean v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->isAvmSupport:Z

    return v0
.end method"""
pdm = pdm[:m_avm.start()] + new_avm + pdm[m_avm.end():]

open(pdm_path, "w", encoding="utf-8").write(pdm)
print("  [patch] PanelDataManager.smali OK")

# 2) PanelItemHolder.smali
pih_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/panel/PanelItemHolder.smali")
pih = open(pih_path, "r", encoding="utf-8").read()
anchor_pih = """    .line 49
    :goto_1
    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v0

    if-gtz v0, :cond_2

    .line 50
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelItemHolder;->mImgIcon:Landroid/widget/ImageView;

    const/4 v1, 0x0

    invoke-virtual {v0, v1}, Landroid/widget/ImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_pih in pih, "Anchor not found in PanelItemHolder.smali"
pih_fixed = """    .line 49
    :goto_1
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelItemHolder;->mImgIcon:Landroid/widget/ImageView;

    invoke-static {}, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->getInstance()Lcom/ecarx/systemui/plugin/panel/PanelDataManager;

    move-result-object v1

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->getContext()Landroid/content/Context;

    move-result-object v1

    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v5

    invoke-static {v1, v2, v5}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/widget/ImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert ".locals 5" in pih, ".locals 5 not found in PanelItemHolder.smali"
pih = pih.replace(".locals 5", ".locals 6", 1)
pih = pih.replace(anchor_pih, pih_fixed, 1)
open(pih_path, "w", encoding="utf-8").write(pih)
print("  [patch] PanelItemHolder.smali OK")

# 3) DockIconView.smali: 第三方图标加载 + updateView 末尾维持 Flyme 隐藏/居中样式
div_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/navigationbar/DockIconView.smali")
div = open(div_path, "r", encoding="utf-8").read()

anchor_div_edit = """    .line 214
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {v1, v2}, Landroid/content/Context;->getDrawable(I)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_div_edit in div, "Anchor drawEditStatus not found in DockIconView.smali"
replace_div_edit = """    .line 214
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v1

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v2

    invoke-static {v0, v1, v2}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
div = div.replace(anchor_div_edit, replace_div_edit, 1)

anchor_div_norm = """    .line 233
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v0}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v0

    if-lez v0, :cond_1

    .line 234
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {v1, v2}, Landroid/content/Context;->getDrawable(I)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_div_norm in div, "Anchor drawNormalStatus not found in DockIconView.smali"
replace_div_norm = """    .line 233
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v1

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v2

    invoke-static {v0, v1, v2}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
div = div.replace(anchor_div_norm, replace_div_norm, 1)

anchor_upd = """    .line 172
    :goto_0
    return-void"""
assert anchor_upd in div, "updateView :goto_0 not found in DockIconView.smali"
div = div.replace(
    anchor_upd,
    """    .line 172
    :goto_0
    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onDockIconUpdated(Landroid/view/View;)V

    return-void""",
    1,
)
open(div_path, "w", encoding="utf-8").write(div)
print("  [patch] DockIconView.smali OK (icons + onDockIconUpdated)")

# 3b) DockFunctionUtils.smali: getLeftMargin 动态按实时 View 屏幕坐标计算
dfu_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/navigationbar/DockFunctionUtils.smali")
dfu = open(dfu_path, "r", encoding="utf-8").read()
m_glm = re.search(r"\.method public getLeftMargin\(Ljava/lang/String;\)I.*?\.end method", dfu, flags=re.S)
assert m_glm, "getLeftMargin not found in DockFunctionUtils.smali"
new_glm = """.method public getLeftMargin(Ljava/lang/String;)I
    .locals 1

    invoke-static {p1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->resolveAcPopupLeftMargin(Ljava/lang/String;)I

    move-result v0

    return v0
.end method"""
dfu = dfu[:m_glm.start()] + new_glm + dfu[m_glm.end():]
open(dfu_path, "w", encoding="utf-8").write(dfu)
print("  [patch] DockFunctionUtils.smali OK (dynamic getLeftMargin)")

# 4) NavigationBarView.smali: 挂载 Flyme Auto 布局引擎、媒体小卡、透明/磨砂底色与日夜同步钩子
nbv_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "navigationbar", "NavigationBarView.smali")
nbv = open(nbv_path, "r", encoding="utf-8").read()

def hook_method_tail(src, sig_regex, inject_smali, label):
    m = re.search(rf"({sig_regex}[\s\S]*?)(\n\s+return-void\n\.end method)", src)
    assert m, f"{label} not found in NavigationBarView.smali"
    return src[:m.start(2)] + "\n" + inject_smali + src[m.start(2):]

nbv = hook_method_tail(
    nbv,
    r"\.method protected onFinishInflate\(\)V",
    "    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->mContext:Landroid/content/Context;\n\n"
    "    invoke-static {p0, v0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarInflated(Landroid/view/ViewGroup;Landroid/content/Context;)V",
    "onFinishInflate",
)
nbv = hook_method_tail(
    nbv,
    r"\.method private onUIModeChanged\(\)V",
    "    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->mContext:Landroid/content/Context;\n\n"
    "    invoke-static {p0, v0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarUiModeChanged(Landroid/view/ViewGroup;Landroid/content/Context;)V",
    "onUIModeChanged",
)
nbv = hook_method_tail(
    nbv,
    r"\.method protected onAttachedToWindow\(\)V",
    "    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarAttached(Landroid/view/ViewGroup;)V",
    "onAttachedToWindow",
)
nbv = hook_method_tail(
    nbv,
    r"\.method protected onDetachedFromWindow\(\)V",
    "    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarDetached(Landroid/view/ViewGroup;)V",
    "onDetachedFromWindow",
)
open(nbv_path, "w", encoding="utf-8").write(nbv)
print("  [patch] NavigationBarView.smali OK")

# 4b) PanelWindowManager.smali:
#     - 编辑面板高度限定在 Dock 栏上方，避免盖住 CarNavigationBar
#     - prepareListData() 实时合并全机已安装第三方应用并释放隐藏槽位占用
#     - showPanelWindow() 每次弹出前刷新一次 prepareListData()
pwm_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "panel", "PanelWindowManager.smali")
pwm = open(pwm_path, "r", encoding="utf-8").read()
anchor_pwm = """    .line 443
    :goto_0
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->mLayoutParams:Landroid/view/WindowManager$LayoutParams;

    return-object v0"""
assert anchor_pwm in pwm, "Anchor :goto_0 not found in PanelWindowManager.smali"
replace_pwm = """    .line 443
    :goto_0
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->mLayoutParams:Landroid/view/WindowManager$LayoutParams;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->mContext:Landroid/content/Context;

    invoke-static {v0, v1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->adjustEditPanelLayoutParams(Landroid/view/WindowManager$LayoutParams;Landroid/content/Context;)V

    return-object v0"""
pwm = pwm.replace(anchor_pwm, replace_pwm, 1)

anchor_prep = """    :cond_1
    move-object v1, v0

    .line 189"""
assert anchor_prep in pwm, "Anchor :cond_1 not found in 820A PanelWindowManager.prepareListData"
replace_prep = """    :cond_1
    move-object v1, v0

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->mContext:Landroid/content/Context;

    invoke-static {v0, v1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->syncPanelAppPackages(Landroid/content/Context;Ljava/util/List;)V

    .line 189"""
pwm = pwm.replace(anchor_prep, replace_prep, 1)

anchor_show = """    .line 452
    invoke-direct {p0}, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->addPanelWindow()V"""
assert anchor_show in pwm, "Anchor showPanelWindow not found in 820A PanelWindowManager.smali"
replace_show = """    .line 452
    invoke-virtual {p0}, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->prepareListData()V

    invoke-direct {p0}, Lcom/ecarx/systemui/plugin/panel/PanelWindowManager;->addPanelWindow()V"""
pwm = pwm.replace(anchor_show, replace_show, 1)

open(pwm_path, "w", encoding="utf-8").write(pwm)
print("  [patch] PanelWindowManager.smali OK (height + live syncPanelAppPackages + show refresh)")

# 5) HvacController.smali: 模拟器环境强制返回支持主副驾座椅加热/通风与全部空调项，实车保持原厂 AdaptAPI 判定
hc_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "manager", "HvacController.smali")
hc = open(hc_path, "r", encoding="utf-8").read()
emu_support_methods = [
    "getAVMSupport",
    "isSupportDriverSeatHeating",
    "isSupportDriverSeatVentilation",
    "isSupportPassengerSeatHeating",
    "isSupportPassengerSeatVentilation",
    "isSupportAc",
    "isSupportAuto",
    "isSupportBlowingMode",
    "isSupportCirculation",
    "isSupportDriverTemp",
    "isSupportPassengerTemp",
    "isSupportDual",
    "isSupportEco",
    "isSupportFan",
    "isSupportFrontDefrost",
    "isSupportFrontDefrostMax",
    "isSupportMaxAc",
    "isSupportPower",
    "isSupportRearDefrost",
]
patched_hc = 0
for mname in emu_support_methods:
    pat = re.compile(rf"(\.method public {mname}\(\)Z\s+\.locals \d+\s*\n)")
    m_hc = pat.search(hc)
    if not m_hc:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_skip_{mname}\n\n"
        f"    const/4 v0, 0x1\n\n"
        f"    return v0\n\n"
        f"    :cond_emu_skip_{mname}\n"
    )
    hc = hc[:m_hc.end(1)] + inject + hc[m_hc.end(1):]
    patched_hc += 1
assert patched_hc >= 10, f"Too few HvacController methods patched: {patched_hc}"

emu_status_methods = [
    "getDriverSeatHeatStatus",
    "getDriverSeatVentilationStatus",
    "getPassengerSeatHeatStatus",
    "getPassengerSeatVentilationStatus",
]
patched_status = 0
for mname in emu_status_methods:
    pat = re.compile(rf"(\.method public {mname}\(\)Lcom/ecarx/xui/adaptapi/FunctionStatus;\s+\.locals \d+\s*\n)")
    m_st = pat.search(hc)
    if not m_st:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_st_{mname}\n\n"
        f"    sget-object v0, Lcom/ecarx/xui/adaptapi/FunctionStatus;->active:Lcom/ecarx/xui/adaptapi/FunctionStatus;\n\n"
        f"    return-object v0\n\n"
        f"    :cond_emu_st_{mname}\n"
    )
    hc = hc[:m_st.end(1)] + inject + hc[m_st.end(1):]
    patched_status += 1
assert patched_status == 4, f"Expected 4 seat status methods, patched {patched_status}"
open(hc_path, "w", encoding="utf-8").write(hc)
print(f"  [patch] HvacController.smali OK ({patched_hc} bool + {patched_status} status)")

# 6) SharedPreferencesManager.smali
spm_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "panel", "SharedPreferencesManager.smali")
spm = open(spm_path, "r", encoding="utf-8").read()
patched_spm = 0
for mname in ("isDriverSeatSupport", "isPassengerSeatSupport"):
    pat = re.compile(rf"(\.method public {mname}\(Landroid/content/Context;\)Z\s+\.locals \d+\s*\n)")
    m_sp = pat.search(spm)
    if not m_sp:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_sp_{mname}\n\n"
        f"    const/4 v0, 0x1\n\n"
        f"    return v0\n\n"
        f"    :cond_emu_sp_{mname}\n"
    )
    spm = spm[:m_sp.end(1)] + inject + spm[m_sp.end(1):]
    patched_spm += 1
assert patched_spm == 2, f"Expected 2 SharedPreferencesManager seat methods, patched {patched_spm}"
open(spm_path, "w", encoding="utf-8").write(spm)
print(f"  [patch] SharedPreferencesManager.smali OK ({patched_spm} emulator-gated)")

# 7) AppReceiver.smali: 覆盖升级（EXTRA_REPLACING=true）时不误删 Dock 上的第三方应用
ar_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "AppReceiver.smali")
ar = open(ar_path, "r", encoding="utf-8").read()
anchor_ar = """    invoke-static {}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;->getInstance()Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;

    move-result-object v1

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;->getRootView()Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;

    move-result-object v1

    invoke-virtual {v1, v0}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->deleteThirdApp(Ljava/lang/String;)V"""
assert anchor_ar in ar, "Anchor deleteThirdApp not found in 820A AppReceiver.smali"
replace_ar = """    invoke-static {p2}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isPackageReplacing(Landroid/content/Intent;)Z

    move-result v1

    if-nez v1, :cond_0

    invoke-static {}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;->getInstance()Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;

    move-result-object v1

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBar;->getRootView()Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;

    move-result-object v1

    invoke-virtual {v1, v0}, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->deleteThirdApp(Ljava/lang/String;)V"""
ar = ar.replace(anchor_ar, replace_ar, 1)
open(ar_path, "w", encoding="utf-8").write(ar)
print("  [patch] AppReceiver.smali OK (ignore EXTRA_REPLACING on upgrade)")
PYEOF

echo "==> [4/5] Patching manifest versionCode=$TARGET_VERSION_CODE, rebuilding APK and injecting classes2.dex..."
python3 - "$WORK/dec/AndroidManifest.xml" "$TARGET_VERSION_CODE" <<'PYEOF'
import struct, sys

manifest_path = sys.argv[1]
new_vc = int(sys.argv[2])
data = bytearray(open(manifest_path, "rb").read())

pos = 8
res_ids = []
patched = 0
while pos + 8 <= len(data):
    ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
    if csize <= 0 or pos + csize > len(data):
        break
    if ctype == 0x0180:
        cnt = (csize - hsize) // 4
        res_ids = list(struct.unpack_from(f"<{cnt}I", data, pos + hsize))
    elif ctype == 0x0102:
        attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, pos + hsize + 8)
        attr_base = pos + hsize + attr_start
        for i in range(attr_count):
            off = attr_base + i * attr_size
            name_idx = struct.unpack_from("<I", data, off + 4)[0]
            val_type = data[off + 15]
            if name_idx < len(res_ids) and res_ids[name_idx] == 0x0101021B and val_type in (0x10, 0x11):
                old_vc = struct.unpack_from("<i", data, off + 16)[0]
                struct.pack_into("<i", data, off + 16, new_vc)
                patched += 1
                print(f"  [manifest] android:versionCode {old_vc} -> {new_vc}")
                break
        if patched:
            break
    pos += csize

assert patched == 1, f"Failed to patch android:versionCode in binary AndroidManifest.xml (patched={patched})"
open(manifest_path, "wb").write(data)
PYEOF

apktool b "$WORK/dec" -o "$WORK/unsigned.apk" >/dev/null
python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PYEOF'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", compression=zipfile.ZIP_STORED) as zf:
    zf.write(dex, "classes2.dex")
print("  [dex] injected classes2.dex")
PYEOF

echo "==> [5/5] Zipaligning and signing with AOSP platform key..."
mkdir -p "$(dirname "$OUT_APK")"
"$BUILD_TOOLS/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --key "$PLATFORM_KEY" \
  --cert "$PLATFORM_CERT" \
  --out "$OUT_APK" \
  "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK" | grep -E "Signer #1 certificate (DN|SHA-1)"
BADGING="$("$BUILD_TOOLS/aapt2" dump badging "$OUT_APK" | awk 'NR==1{print}')"
echo "  [badging] $BADGING"
echo "$BADGING" | grep -q "versionCode='$TARGET_VERSION_CODE'" || { echo "ERROR: versionCode verification failed!" >&2; exit 1; }
ls -lh "$OUT_APK"
echo "DONE: $OUT_APK"
