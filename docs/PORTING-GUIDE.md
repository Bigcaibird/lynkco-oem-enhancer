# 其他车机 / 固件版本自行适配开发指南

> 本文档面向希望将 `lynkco-oem-enhancer` 适配到**非官方维护版本**的开发者与车友。  
> 目前官方仅维护并实测 **领克 820A（753 / AAOS 9 / API 28）** 与 **领克 E03（521 / AAOS 10 / API 29）** 两个目标版本；其他芯片平台、车型或不同固件版本，可按本文档基于本开源仓库自行适配，或直接复制文末的 **[第 6 章：AI 自动适配提示词](#6-ai-自动适配提示词可直接复制使用)** 交给 AI 编程助手完成改造。

> **开源协议提醒**：本项目采用 **[CC BY-NC-SA 4.0](../LICENSE)** 协议开源。基于本仓库适配新版本时，须保留原作者（**Bigcaibird**）署名与原仓库链接，**严禁用于任何商业/收费用途**，且公开发布衍生作品时必须以相同协议开源。

---

## 目录

1. [工作原理与为什么需要适配](#1-工作原理与为什么需要适配)
2. [前期准备：环境、签名与提取原厂 APK](#2-前期准备环境签名与提取原厂-apk)
3. [逆向分析你的原厂桌面 APK（核心定位清单）](#3-逆向分析你的原厂桌面-apk核心定位清单)
4. [逐文件代码改造清单](#4-逐文件代码改造清单)
5. [构建打包、安装验证与安全回退](#5-构建打包安装验证与安全回退)
6. [AI 自动适配提示词（可直接复制使用）](#6-ai-自动适配提示词可直接复制使用)

---

## 1. 工作原理与为什么需要适配

### 1.1 定点增强打包原理

本仓库**不包含任何原厂闭源 APK**，也不会替换掉整套原厂桌面，而是采用「**原厂底座 + 引擎外挂 + 极薄 Smali 钩子**」的方案：

```text
你的原厂桌面 APK (oem-apks/<target>/base.apk)
        │
        ▼  [1] apktool d 反编译
  原厂 Smali / AndroidManifest / res
        │
        ├──▶ [2] 注入 8 处极薄 Smali 钩子 + Manifest 权限/组件/uiMode + 网格边距 dimens
        │
        ├──▶ [3] Gradle 编译本仓库 Kotlin 增强引擎 (assembleSystem)
        │        注入为 classes2.dex（零第三方运行时依赖，不与原厂类冲突）
        │
        ▼  [4] apktool b 回编 + 注入 classes2.dex + zipalign + AOSP platform 证书重签
  dist/LynkScape-OEM-<TARGET>-<FW>-<VER>-<CHANNEL>.apk
        │
        ▼  [5] 提升 versionCode (>999)，adb install -r -g 直接覆盖安装到车机
```

### 1.2 为什么不同车机 / 固件版本不能直接混装

1. **原厂 Smali 锚点与混淆差异**：例如 820A（753）原厂 `ecarx.launcher3` 未混淆，而 E03（521）经过混淆（`LauncherImpl`、`LauncherAppWidgetInfo`、`Workspace` 等内部字段/方法名变成了 `OooO0o0`、`o000o00` 等）。哪怕是同芯片的不同小版本固件，混淆映射或行号结构也可能变化。
2. **屏幕分辨率、DPI 与底栏高度差异**：820A 为 `1920×1080 @ 160dpi`（资源目录 `values-sw1080dp`，底栏 `96dp`），E03 为 `1920×1080 @ 240dpi`（资源目录 `values-sw720dp`，底栏 `91dp`）。直接混装会导致卡片裁切、边距错位或画中画比例异常。
3. **Android API 与系统行为差异**：API 28（AAOS 9）与 API 29+（AAOS 10+）在虚拟屏任务迁移（`moveTaskToDisplay`）、`IActivityTaskManager`、媒体键监听、硬件加速默认开关等方面行为不同。
4. **车辆信号与外围系统插件差异**：胎压原始单位（820A 为 `kPa`、E03 为 `Bar`）、语音键底层拦截策略、仪表主题支持、以及配套修改版 `XCSystemUIPlugin` / `MediaCenter` 均与具体固件强绑定。
5. **内置防混装保护**：打包脚本会在 `AndroidManifest.xml` 中写入 `<meta-data android:name="com.cardesk.oem.target" android:value="<target>" />`，防止跨机型误装。

---

## 2. 前期准备：环境、签名与提取原厂 APK

### 2.1 开发机环境要求

推荐 macOS 或 Linux（Windows 建议使用 WSL2）：

| 工具 | 要求版本 | 说明 |
|---|---|---|
| JDK | **JDK 17** | 通过 `JAVA_HOME` 指定 |
| Gradle | **8.7** | 项目使用 AGP `8.5.2` + Kotlin `1.9.24`（可通过 `CARDESK_GRADLE` 指定） |
| Android SDK | `platforms;android-29`、`build-tools;34.0.0` | `compileSdk = 29`，打包脚本需要 `zipalign`、`apksigner`、`aapt2` |
| `apktool` | **2.9.x+** | 必须在 `PATH` 中可执行（用于反编译与回编原厂 APK） |
| `python3` / `zip` / `unzip` / `adb` | 系统自带或包管理器安装 | 打包脚本内嵌 Python 补丁逻辑 |

> **环境路径提示**：`tools/build-oem-enhanced-launcher.sh` 默认优先读取上级目录 `../toolchain/`（作者本机目录结构），并带 `--offline` 参数。外部开发者首次构建时：
> - 通过环境变量指定本机工具路径：`JAVA_HOME`、`ANDROID_HOME`、`CARDESK_GRADLE`、`GRADLE_USER_HOME`；
> - 若 `build-tools` 不在 `$TOOLCHAIN/sdk/build-tools/34.0.0`，将脚本中的 `BUILD_TOOLS` 改为 `"$ANDROID_HOME/build-tools/34.0.0"`；
> - 首次拉取 Gradle 插件与依赖时，临时移除脚本中 `assembleSystem` 末尾的 `--offline`。

### 2.2 准备签名密钥（最关键前置条件）

开源仓库出于合规要求**未包含 `platform-key/`**。要免刷 `/system` 直接覆盖安装原厂桌面，新包**必须使用与你车机原厂桌面完全一致的签名证书**。

1. **先校验你的原厂桌面证书指纹**：
   ```bash
   apksigner verify --print-certs oem-apks/<target>/base.apk
   # 或使用 keytool
   keytool -printcert -jarfile oem-apks/<target>/base.apk
   ```
2. **对照判断**：
   - 若证书主体为标准 AOSP 公开测试平台密钥（常见 `CN=Android, OU=Android, O=Android, L=Mountain View, ST=California, C=US`），可从 AOSP 官方源码仓库（`build/target/product/security/`）获取对应的 `platform.pk8` 与 `platform.x509.pem`，放入本仓库 `platform-key/` 目录，供打包脚本调用 `apksigner` 重签。
   - **重要前置限制（私钥车机不适用）**：如果你的车机系统使用的是**车厂私有签名密钥**（而非公开的 AOSP platform 密钥），则**既无法覆盖安装原厂桌面，也无法获取系统级车控权限**。请务必先执行上面的证书校验确认车机使用的是公开 AOSP platform 签名后再开始适配。

### 2.3 从目标车机采集系统信息与原厂 APK

在安全驻车状态下连接车机 ADB，执行以下命令采集完整资料（将 `<target>` 替换为你自定义的标识，如 `820a_760`、`e03_512`、`e04_xxx`）：

```bash
TARGET="<你的目标ID，如 e03_512>"
mkdir -p "oem-apks/${TARGET}"

# 1. 记录系统基础参数（后续配置和喂给 AI 都非常有用）
adb shell "
echo '=== BUILD ==='
getprop ro.build.version.sdk
getprop ro.build.version.release
getprop ro.product.cpu.abi
getprop ro.product.cpu.abilist
getprop ro.build.display.id
getprop ro.build.fingerprint
echo '=== DISPLAY ==='
wm size
wm density
echo '=== HOME ==='
cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
" > "oem-apks/${TARGET}/device-info.txt"

# 2. 找到原厂桌面包名与路径并拉取原厂 APK（同时留存一份备份！）
LAUNCHER_PKG="ecarx.launcher3"   # 若上面 HOME 解析出其他包名，请替换为实际包名
LAUNCHER_PATH=$(adb shell pm path "$LAUNCHER_PKG" | head -n 1 | sed 's/package://g' | tr -d '\r')
echo "OEM Launcher APK: $LAUNCHER_PATH"
adb pull "$LAUNCHER_PATH" "oem-apks/${TARGET}/base.apk"
cp "oem-apks/${TARGET}/base.apk" "oem-apks/${TARGET}/base-backup.apk"

# 3. 检查车机上的原厂 AppWidget 提供方（用于填写 OemTargetProfile 的包名映射）
adb shell dumpsys appwidget > "oem-apks/${TARGET}/dumpsys-appwidget.txt"

# 4. 查看 SystemUI 导航栏/底栏高度及窗口布局（用于确定 OEM_DOCK_HEIGHT_DP）
adb shell dumpsys window windows | grep -E "NavigationBar|StatusBar|mFrame|mDisplay" > "oem-apks/${TARGET}/dumpsys-window.txt"

# 5. （可选）检查车机已安装的 ecarx 关联系统包（媒体中心、SystemUI 插件、语音等）
adb shell pm list packages | grep -iE "ecarx|geely|lynk|autonavi|gkai" > "oem-apks/${TARGET}/ecarx-packages.txt"
```

---

## 3. 逆向分析你的原厂桌面 APK（核心定位清单）

用 `apktool` 解包你刚提取的原厂桌面 APK：

```bash
apktool d -f -o "/tmp/oem-inspect-${TARGET}" "oem-apks/${TARGET}/base.apk"
```

接下来需要重点核对 **3 块内容**：资源与 Manifest、8 处 Smali 钩子锚点、19 项运行时反射映射。

### 3.1 核对 Manifest 与屏幕边距资源

1. 打开 `/tmp/oem-inspect-${TARGET}/AndroidManifest.xml`：
   - 核对 `package` 属性（通常为 `ecarx.launcher3`）；
   - 核对主桌面 Activity（通常为 `ecarx.launcher3.Launcher`）和应用抽屉 Activity（通常为 `ecarx.launcher3.AppPane`）；
   - 记录原始 `versionCode`（打包脚本需保证新 `versionCode` 大于原厂值，默认取自 `version.properties`）。
2. 查找匹配的 `dimens.xml`：
   ```bash
   grep -rn "workspace_cell_width\|celllayout_left_padding\|device_padding_bottom\|page_indicator_margin_bottom" "/tmp/oem-inspect-${TARGET}/res/"
   ```
   - 根据屏幕短边 dp（`shortSidePx / (densityDpi / 160)`）确认命中的资源限定符目录：
     - `1920×1080 @ 160dpi` → 短边 `1080dp` → `values-sw1080dp/dimens.xml`
     - `1920×1080 @ 240dpi` → 短边 `720dp` → `values-sw720dp/dimens.xml`
     - 其他分辨率/DPI（例如 `1920×720`、`2560×1440`、`1280×720`）请以实际反编译结果为准。
3. 确定 `OEM_DOCK_HEIGHT_DP`：
   - 从 `dumpsys-window.txt` 中读取底部 `NavigationBar` 的实际像素高度 `navHeightPx`，按 `navHeightPx / (densityDpi / 160)` 换算为 dp。
   - 例如 820A 为 `96dp`（160dpi 下 96px），E03 为 `91dp`（240dpi 下 137px）。

### 3.2 核对 8 处 Smali 钩子锚点（`tools/build-oem-enhanced-launcher.sh`）

打包脚本目前支持两套内置钩子模板：`820a_launcher3`（未混淆）与 `e03_launcher`（混淆）。在反编译目录中逐一核对下表 8 处钩子：

| # | 目标文件 | 钩子作用 | 如何定位锚点 | 关键注意事项 |
|---|---|---|---|---|
| 1 | `Launcher.smali` | 在 `onResume` / `onPause` / `onStop` / `onDestroy` / `onNewIntent` 通知 `OemCardEnhancer` | 直接打开 `Launcher.smali` 检查这 5 个生命周期方法 | **踩坑高发点**：脚本当前假定 `onPause` 和 `onNewIntent` 原文件未定义而直接追加。若你的固件里**已经存在** `onPause` 或 `onNewIntent`，必须改为正则插入，否则 `apktool b` 会报重复方法错！ |
| 2 | 绑定 Widget 的 `Runnable`（820A 为 `LauncherImpl$32.smali`，E03 为 `oO00OOo0.smali`） | 在 `run()` 开头调 `prepareWidgetLayout(item)`，在 `return-void` 前调 `onBindAppWidget(impl, item)` | 在 `smali/ecarx/launcher3/` 中搜索字符串 `"add widget id="` | 核对该类中持有 `LauncherImpl` 实例和 `LauncherAppWidgetInfo` 实例的两个 `synthetic` 字段名（例如 E03 为 `OooO0Oo` 和 `OooO00o`），确认寄存器 `v0`/`v1` 在 `.locals` 范围内。 |
| 3 | `AppPane.smali` | 替换 `moveTaskToBack(Z)Z` 为 `OemCardEnhancer.returnToOemHome(Activity)Z`，防止从应用抽屉返回时误露全屏高德 | 在 `AppPane.smali` 中搜索 `moveTaskToBack(Z)Z` | 检查调用指令是 `invoke-virtual` 且返回 `Z`。 |
| 4 | `EcarxAppFilter.smali` | 解除原厂应用抽屉对桌面自身包名的隐藏过滤，让「LynkScape增强设置」图标显示出来 | 搜索 `const-string` 匹配的桌面包名（如 `"ecarx.launcher3"`） | 确认寄存器名（可能是 `v0` 或其他寄存器，如不同需放宽正则）。 |
| 5 | `Workspace.smali` | 保护编辑模式遍历逻辑，避免长按卡片时对自定义 `OemScenePageHost` 做 `check-cast` 导致 `ClassCastException`，并在结束时回调 `onWorkspaceEditModeChanged` | 搜索 `setEditMode(Z)V` | 核对 `.locals` 数量、循环寄存器（`v0`/`v2`/`v4`/`v5`）以及接口名（未混淆为 `Workspace$IAllItemsOperator`，混淆版如 E03 需动态匹配）。 |
| 6 | `LauncherImpl`（或混淆类名）中的 `completeAddAppWidget` | 从原厂「+ 添加卡片」新增自研小组件后立刻挂载实时视图 | 搜索 `addWidgetToAutoAdvanceIfNeeded` 或 `"desktop_widget_module_add_click"` | 核对 `LauncherImpl` 实例和 `LauncherAppWidgetInfo` 对应的寄存器编号（820A 是 `v0, v13`，E03 是 `v0, v1`）。 |
| 7 | `LauncherModel.smali` | ① 若有 `WIDGET_PACKAGE_WHITE_LIST`，放行自身包名；② 在 `updateWorkspaceScreenOrder` 开头调用 `filterVirtualScreenIds` 防止虚拟屏落库 | 搜索 `WIDGET_PACKAGE_WHITE_LIST` 与 `updateWorkspaceScreenOrder` | 若 `updateWorkspaceScreenOrder` 被混淆，需通过操作表名 `"workspaceScreens"` 反查对应方法名并拿到 `ArrayList` 参数寄存器。 |
| 8 | `BaseActivity.smali` | 在 `onConfigurationChanged` 中回调 `onLauncherConfigChanged`，配合 Manifest 追加 `uiMode` 实现原地日夜切换不重建 Activity | 打开 `BaseActivity.smali` 搜索 `onConfigurationChanged` | 确保 `Launcher` 继承自 `BaseActivity`；若不是，将钩子移到实际处理 `onConfigurationChanged` 的基类。 |

### 3.3 核对 19 项运行时反射映射（`OemCardEnhancer.kt`）

`app/src/main/java/com/cardesk/launcher/oem/OemCardEnhancer.kt` 通过 `readFieldAny` / `writeIntFieldAny` / `findMethodAny` 反射操作原厂桌面对象。**如果目标固件经过混淆且符号名与 E03-521 不同，只需在对应的候选列表中追加新固件的符号名即可（兼容所有旧版本）**：

| 原厂类 | 语义 / 用途 | 820A (753) 未混淆名 | E03 (521) 混淆名 | `OemCardEnhancer.kt` 位置参考 |
|---|---|---|---|---|
| `LauncherAppWidgetInfo` | Widget 的 `ComponentName` | `providerName` | `OooOOo` | `prepareWidgetLayout` / `onBindAppWidget`（带按类型兜底） |
| `LauncherAppWidgetInfo` | 宿主 `AppWidgetHostView` | `hostView` | `OooOo0O` | `onBindAppWidget`（带按类型兜底） |
| `ItemInfo`（父类） | 所在屏幕 ID (`long`) | `screenId` | `OooO0Oo` | `onBindAppWidget` |
| `ItemInfo`（父类） | 网格列坐标 `cellX` (`int`) | `cellX` | `OooO0o0` | `prepareWidgetLayout` / `onBindAppWidget` / `applyWideHostViewSpan` |
| `ItemInfo`（父类） | 网格行坐标 `cellY` (`int`) | `cellY` | `OooO0o` | 同上 |
| `ItemInfo`（父类） | 横向跨度 `spanX` (`int`) | `spanX` | `OooO0oO` | 同上 |
| `ItemInfo`（父类） | 纵向跨度 `spanY` (`int`) | `spanY` | `OooO0oo` | 同上 |
| `CellLayout$LayoutParams` | 布局列 `cellX` (`int`) | `cellX` | `OooO00o` | `applyWideHostViewSpan` |
| `CellLayout$LayoutParams` | 布局行 `cellY` (`int`) | `cellY` | `OooO0O0` | `applyWideHostViewSpan` |
| `CellLayout$LayoutParams` | 临时列 `tmpCellX` (`int`) | `tmpCellX` | `OooO0OO` | `applyWideHostViewSpan` |
| `CellLayout$LayoutParams` | 临时行 `tmpCellY` (`int`) | `tmpCellY` | `OooO0Oo` | `applyWideHostViewSpan` |
| `CellLayout$LayoutParams` | 布局横跨 `cellHSpan` (`int`) | `cellHSpan` | `OooO0o` | `applyWideHostViewSpan` |
| `CellLayout$LayoutParams` | 布局纵跨 `cellVSpan` (`int`) | `cellVSpan` | `OooO0oO` | `applyWideHostViewSpan` |
| `LauncherImpl` | 持有宿主 `Activity` | `getActivity()` / `mContext` | `o00ooo` / `o00o0O` | `extractActivity`（带按类型兜底） |
| `Workspace` | 按 screenId 查页索引 `(J)I` | `getPageIndexForScreenId` | `o000o00` | `mountScenePageIfNeeded` / `ensureSplitHomePageIfMissing` |
| `Workspace` | 按 screenId 取 `CellLayout` `(J)CellLayout` | `getScreenWithId` | `oooo00o` | 同上 |
| `Workspace` | 插入新屏 `(JI)J` | `insertNewWorkspaceScreen` | `o000oo0` | 同上 |
| `Workspace` | 按页索引查 screenId `(I)J` | `getScreenIdForPageIndex` | `o000o00o` | `describeWorkspacePages` |
| `Workspace` | 屏序列表 `ArrayList<Long>` | `getScreenOrder()` / `mScreenOrder` | `o000000` | `readWorkspaceScreenOrder` |
| `Workspace` | 默认首页索引 (`int`) | `mDefaultPage` / `mOriginalDefaultPage` | `oo0o0Oo` / `o0OO00O` | `writeWorkspaceDefaultPage` |
| `Workspace` | 滑回默认首页 | `snapToPage(I)` / `setCurrentPage(I)` | `o00O00O(Z)` | `snapWorkspaceToFirstPage` |
| `CellLayout` | 向网格添加视图 `(View,I,I,LP,Z)Z` | `addViewToCellLayout` | `OooO0OO` | `mountScenePageIfNeeded` / `ensureSplitHomePageIfMissing` |
| `BaseActivity` | 阻止日夜切换触发重载 | `setNeedReload(Z)` / `isNeedReload` | `OooO0oO` / `OooO0o0` | `clearBaseActivityNeedReload` |

---

## 4. 逐文件代码改造清单

建议先新建一个 Git 分支（例如 `git checkout -b port/<target>`），按「必改项 → 按需适配项」顺序修改，**切勿破坏原有的 `820a` 和 `e03` 目标逻辑**。

### 4.1 必改项（最小可运行闭环）

#### ① 新增目标配置文件：`targets/<target>.env`

参考 `targets/820a.env`（AAOS 9 / 未混淆系）或 `targets/e03.env`（AAOS 10+ / 混淆系）新建 `targets/<target>.env`：

```bash
# 示例：targets/e03_512.env
OEM_TARGET=e03_512
OEM_FIRMWARE_VER=512
OEM_DISPLAY_NAME="Lynkco E03 (512)"
OEM_PACKAGE=ecarx.launcher3
# 若 Smali 锚点与 820a_launcher3 / e03_launcher 完全一致可直接复用，否则新建 profile 名并在打包脚本中加分支
OEM_HOOK_PROFILE=e03_launcher
# 填写独立前缀，与官方 820a / e03 隔离
OEM_UPDATE_PREFIX=oem-enhancer/custom-e03-512
# 按第 3.1 节实测的底栏 dp 高度填写
OEM_DOCK_HEIGHT_DP=91

# ⚠️ 强烈建议初次适配时将以下配套系统插件全部置空/清零，
# 防止误装官方 820A-753 / E03-521 专用的 SystemUI 或 MediaCenter 修改版导致系统异常！
OEM_DOCK_RRO_ASSET=
OEM_DOCK_RRO_PKG=
OEM_DOCK_RRO_VERSION=0
OEM_SYSTEMUI_PLUGIN_ASSET=
OEM_SYSTEMUI_PLUGIN_PKG=
OEM_SYSTEMUI_PLUGIN_VERSION=0
OEM_MEDIACENTER_ASSET=
OEM_MEDIACENTER_PKG=
OEM_MEDIACENTER_VERSION=0

OEM_APK_DEFAULT="$CARDESK_DIR/oem-apks/e03_512/base.apk"
```

#### ② 补全目标描述：`app/src/main/java/com/cardesk/launcher/oem/OemTargetProfile.kt`

- 在 `displayName` 的 `when (targetId)` 中新增你的目标展示名称；
- 核对 `launcherActivityClass`、`workspaceClassName`、`cellLayoutParamsClassName`；
- 根据第 2.3 节采集的 `dumpsys-appwidget.txt`，核对并补充 4 个槽位判定函数：
  - `isWeatherWidgetPackage(pkg)`
  - `isNavWidgetPackage(pkg)`
  - `isMediaSlotPackage(pkg)`
  - `isVehicleSlotPackage(pkg)`

#### ③ 适配打包脚本：`tools/build-oem-enhanced-launcher.sh`

1. **`layout_overrides`（网格边距优化）**：
   - 按目标屏幕分辨率与 DPI 新增 `oem_target` 条目，对应正确的 `values-swXXXdp` 目录和 dp 值（换算公式：`dp = px / (densityDpi / 160)`）；
   - 如果暂时不想改动原厂桌面网格边距，可以先不加该条目，保持原厂 `dimens.xml` 原样。
2. **Smali 钩子分支**：
   - 将脚本中 `if hook_profile not in ("820a_launcher3", "e03_launcher"):` 放行你新增的 `OEM_HOOK_PROFILE`（若复用已有 profile 则无需新增，只需确认 8 处锚点均能精准匹配）。
   - 如果目标固件不是纯 `arm64-v8a`（如含 32 位 `armeabi-v7a` 或 `x86_64`），构建时传入 `KEEP_ALL_ABIS=1` 或调整 ABI 裁剪段。
   - 如果目标桌面包名**不是** `ecarx.launcher3`，需将脚本中硬编码的 `ecarx.launcher3.artwork`、`ecarx.launcher3.apkprovider`、`ecarx.launcher3.Launcher`、`smali/ecarx/launcher3` 以及 `EcarxAppFilter` 字符串同步改为基于 `$OEM_PACKAGE` 动态生成。

#### ④ 补齐反射符号与目标判断：`app/src/main/java/com/cardesk/launcher/oem/OemCardEnhancer.kt`

- 对照第 3.3 节对照表，把新固件中**新增的混淆字段名/方法名**追加到对应的 `readFieldAny(...)`、`writeIntFieldAny(...)`、`findMethodAny(...)` 参数列表中；
- 检查文件中显式按 `OemTargetProfile.targetId == "e03"` 判断的位置（例如 `initialBottomPad`、`startDockRowWatch`），按你的目标机型是否属于 E03 系（CellLayout 全屏高度 / Hotseat 行为）做对应归类。

---

### 4.2 按需适配项（全仓库按平台/机型分支总表）

如果你的目标车机属于新系列（而非单纯的 820A / E03 小版本升级），请逐项核查以下模块：

| 文件 | 涉及能力 | 820A vs E03 差异说明 | 新版本如何处理 |
|---|---|---|---|
| `app/src/main/java/com/cardesk/launcher/core/PlatformProfile.kt` | 平台自动识别 & 车控通道优先级 | 按 `dpi <= 160 && longest >= 1800` 判为 820A，`dpi in 161..260` 判为 E03；分别决定 `ADAPTAPI` / `ECARX` / `CARLIB` 优先级 | 检查你的分辨率与 DPI 会落入哪个分支，必要时新增 `CarPlatform` 枚举或调整识别条件 |
| `app/src/main/java/com/cardesk/launcher/vehicle/AdaptapiTpms.kt` | 胎压原始单位 | `E820A` 按 `kPa`，`E03` 按 `Bar` | 实车观察胎压数值是否差 100 倍，调整对应平台映射 |
| `app/src/main/java/com/cardesk/launcher/vehicle/AdaptapiInputHub.kt` | 方控语音键底层拦截 | `targetId == "e03"` 时跳过 `Input.create()`，避免干扰原厂物理按键与驾驶模式旋钮 | E03 系衍生目标应同样跳过；其他车型按实测决定 |
| `app/src/main/java/com/cardesk/launcher/core/media/OfficialMediaBridge.kt` | 系统媒体键监听 | `targetId == "e03"` 启用 `MediaSessionManager.OnMediaKeyListener` 接管媒体键 | E03 系（API 29+）可按需纳入此分支 |
| `app/src/main/java/com/cardesk/launcher/cluster/ClusterThemeService.kt` | 仪表主题叠加 | `isSupported()` 目前仅对 `targetId == "820a"` 返回 `true` | 若是 820A 其他固件可放行，非 820A 建议保持关闭或单独适配副屏几何参数 |
| `app/src/main/java/com/cardesk/launcher/oem/OemAppDockBackdrop.kt` & `OemDockHomeButton.kt` | 旧版底栏垫板与悬浮 Home 键 | 820A 禁止 `am crash com.android.systemui`（防 PluginManager 崩溃保护导致 360 图标消失） | 建议对不确定 SystemUI 保护机制的新车型同样谨慎调用 `am crash` |
| `app/src/main/java/com/cardesk/launcher/oem/OemPluginInstaller.kt` & `app/src/main/java/com/cardesk/launcher/ui/SettingsOverlay.kt` | 一键安装云端系统插件 | 会根据 `targetId` 筛选云端 `XCSystemUIPlugin` / `MediaCenter` / `AIXiaokaGUI` 插件 | **务必隔离！** 仅当 `targetId` 精确匹配已适配插件版本时才展示安装项，切勿让未知固件下载 820A-753 或 E03-521 的闭源系统插件 |

> **进阶：适配配套底部 Dock 插件（`XCSystemUIPlugin`）**  
> 本仓库已开源 `tools/build-820a-systemui-plugin.sh` 与 `tools/build-e03-systemui-plugin.sh`，用于给原厂 `XCSystemUIPlugin.apk` 注入 Flyme Auto 风格透明/磨砂底栏、媒体小卡和第三方应用 Dock 解锁。若你也想为自己的固件定制底栏插件，可提取车机原厂 `XCSystemUIPlugin.apk` 后，参照上述两个脚本的补丁逻辑单独适配，**切勿直接跨固件安装**。

---

## 5. 构建打包、安装验证与安全回退

### 5.1 构建命令

```bash
# 按需指定本机工具链环境变量（若与默认 ../toolchain 路径不同）
export JAVA_HOME="/path/to/jdk-17"
export ANDROID_HOME="/path/to/android-sdk"
export CARDESK_GRADLE="gradle"

# 执行定向打包（preview 通道）
bash tools/build-oem-enhanced-launcher.sh \
  --target <你的target> \
  --channel preview \
  --oem-apk "oem-apks/<你的target>/base.apk" \
  --out "dist/test-<你的target>.apk"
```

打包成功后会输出：
- 证书校验结果（`Signer #1 certificate DN / SHA-1`），请确认与第 2.2 节原厂 APK 证书一致；
- 最终安装包：`dist/test-<你的target>.apk` 及带版本号的发行副本 `dist/LynkScape-OEM-<TARGET>-<FW>-<VER>-preview.apk`。

### 5.2 安装与实车/模拟器验收清单

```bash
# 覆盖安装（-r 保留数据，-d 允许降级调试，-g 自动授予运行时权限）
adb install -r -d -g "dist/test-<你的target>.apk"

# 实时抓日志观察初始化与反射是否全部命中
adb logcat -c
adb logcat -v time | grep -iE "OemCardEnhancer|CarDesk|AndroidRuntime|FATAL|NoSuchField|NoSuchMethod|ClassCastException"
```

**逐项验收 Checklist**：

- [ ] **冷启动无崩溃**：安装后桌面自动拉起，`logcat` 无 `FATAL EXCEPTION`，且 `OemCardEnhancer` 日志能看到 `onBindAppWidget`、`scene page` 挂载成功，无 `NoSuchFieldException` / `NoSuchMethodException`。
- [ ] **首页分栏与高德画中画**：画中画卡片正常渲染、拖动分栏条流畅、切去全屏应用再按 Home 返回后画中画自动恢复不黑屏。
- [ ] **原厂应用抽屉与设置入口**：能看到「LynkScape增强设置」图标并正常打开；从应用抽屉返回桌面时不会误露出后台全屏高德。
- [ ] **编辑模式与添加卡片**：长按原厂桌面卡片进入编辑模式不崩溃；通过原厂「+ 添加卡片」添加自研卡片后能立刻显示实时内容。
- [ ] **日夜模式切换**：触发日间/夜间切换后，桌面原地刷新不闪烁重启、首页不空白、画中画不弹全屏。
- [ ] **车辆数据与按键**：车控、胎压单位、方控按键、媒体歌词同步表现正常。

### 5.3 常见问题速查

| 现象 / 报错 | 常见原因 | 解决方案 |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名证书与车机原厂系统不一致 | 核对第 2.2 节，确认 `platform-key/` 与原厂 APK 证书 SHA-1 完全一致 |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | 新包 `versionCode` 小于车机当前已装版本 | 调大 `version.properties` 中的 `versionCode` 或加 `-d` 参数 |
| `apktool b` 报重复方法（如 `onPause` / `onNewIntent`） | 目标固件 `Launcher.smali` 本身已定义该方法 | 将脚本中直接拼接改为正则向已有方法 `return-void` 前插入钩子调用 |
| 打包阶段断言失败（`Could not locate bindAppWidget Runnable` / `anchor not found`） | 目标固件 Smali 类名、字段名、寄存器或字符串有变化 | 打开 `/tmp/oem-inspect-<target>` 中对应 Smali 文件核对上下文，为该 `OEM_HOOK_PROFILE` 补充精准正则 |
| 桌面起来但场景页没挂上 / 卡片大小异常 | 反射字段或方法名与新固件混淆名不匹配 | 查 `logcat` 中 `OemCardEnhancer` 告警，对照第 3.3 节补齐混淆名 |
| 日夜切换后首页变空白 | `LauncherModel.updateWorkspaceScreenOrder` 钩子未命中，虚拟屏 ID 落库 | 检查脚本输出是否打印 `Hooked LauncherModel.updateWorkspaceScreenOrder`，如混淆则按 `"workspaceScreens"` 定位并补钩 |
| 界面整体卡顿掉帧 | 原厂 Manifest 未开硬件加速或未注入 `hardwareAccelerated="true"` | 核对最终 APK 的 `AndroidManifest.xml` 中 `<application>` 已带 `android:hardwareAccelerated="true"` |

### 5.4 安全回退 / 救砖命令

若测试包在车机上出现反复闪退或异常，随时通过 ADB 一键回退到原厂内置版本（不会丢原厂系统）：

```bash
# 方法 1（推荐）：直接卸载对系统应用的覆盖更新，立即恢复 /system 原厂自带版本
adb shell pm uninstall-system-updates ecarx.launcher3

# 方法 2：重装提前备份的原厂 APK
adb install -r -d "oem-apks/<你的target>/base-backup.apk"

# 恢复后拉起桌面
adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME
```

---

## 6. AI 自动适配提示词（可直接复制使用）

你可以把本仓库克隆到本地，按第 2.3 节把车机的 `base.apk`、`device-info.txt`、`dumpsys-appwidget.txt`、`dumpsys-window.txt` 放入 `oem-apks/<target>/`，然后打开任意支持读写本地文件与命令行的 AI 编程工具（如 Claude Code、Cursor、Codex、Gemini CLI、Antigravity 等），**填写下方表单并整段发送给 AI**：

````markdown
你现在需要帮我将开源仓库 `lynkco-oem-enhancer` 适配到我的车机版本。请严格遵守本仓库架构与安全红线，分阶段完成分析、改造和构建验证。

### 【我的车机信息表单（请先填写）】
- 目标自定义 ID（小写字母/数字/下划线，如 `e03_512` / `820a_760`）：`<填写 target_id>`
- 车型 / 芯片平台 / 固件版本：`<例如：领克 03 / E03 / 512 固件>`
- Android 版本与 API Level：`<例如：Android 10 / API 29>`
- 屏幕分辨率与 DPI：`<例如：1920x1080 @ 240dpi>`
- 底部导航栏/Dock 高度（如已知）：`<例如：137px / 91dp，或填“请从 dumpsys-window.txt 分析”>`
- 原厂桌面包名：`<默认 ecarx.launcher3，如不同请填写>`
- 原厂桌面 APK 本地路径：`<例如：oem-apks/e03_512/base.apk>`
- 已采集的设备信息目录（可选）：`<例如：oem-apks/e03_512/，内含 device-info.txt / dumpsys-appwidget.txt / dumpsys-window.txt>`
- 签名密钥状态：`<例如：已准备好 platform-key/platform.pk8 与 platform.x509.pem / 暂未准备仅先完成代码适配>`

---

### 【强制执行流程】

#### 阶段 1：通读仓库基线与适配指南
1. 先阅读 `docs/PORTING-GUIDE.md`、`targets/820a.env`、`targets/e03.env`、`tools/build-oem-enhanced-launcher.sh`、`app/src/main/java/com/cardesk/launcher/oem/OemTargetProfile.kt` 与 `app/src/main/java/com/cardesk/launcher/oem/OemCardEnhancer.kt`。
2. 理解现有 `820a`（未混淆）和 `e03`（混淆）两套目标的差异与实现边界。

#### 阶段 2：反编译并实证分析我的原厂桌面 APK（先分析，不盲改）
1. 使用 `apktool d -f` 将我提供的原厂桌面 APK 解包到临时目录（不要提交进仓库）。
2. 逐项检查并记录真实证据（**严禁猜测任何类名、字段名、方法名或寄存器编号，必须从反编译的 Smali 与 XML 中实证读取**）：
   - `AndroidManifest.xml`：包名、主 Launcher Activity、AppPane Activity、`versionCode`、`configChanges`、`hardwareAccelerated`；
   - `res/values*/dimens.xml`：匹配我屏幕分辨率与 DPI 的资源目录、`workspace_cell_width/height`、`celllayout_*_padding`、`device_padding_bottom`、`page_indicator_margin_bottom`；
   - **8 处 Smali 钩子锚点**：
     1. `Launcher.smali`（重点检查 `onPause` / `onNewIntent` / `onResume` / `onStop` / `onDestroy` 是否已存在，防止重复定义方法）；
     2. 含 `"add widget id="` 的 `bindAppWidget` Runnable 类名、字段名、寄存器；
     3. `AppPane.smali` 的 `moveTaskToBack(Z)Z`；
     4. `EcarxAppFilter.smali` 的自包名过滤；
     5. `Workspace.smali` 的 `setEditMode(Z)V` 接口名、`.locals` 和寄存器；
     6. `completeAddAppWidget` 锚点（`addWidgetToAutoAdvanceIfNeeded` 或 `"desktop_widget_module_add_click"`）；
     7. `LauncherModel.smali` 的 `WIDGET_PACKAGE_WHITE_LIST` 与 `updateWorkspaceScreenOrder`（若混淆则按 `"workspaceScreens"` 反查）；
     8. `BaseActivity.smali` 的 `onConfigurationChanged(Landroid/content/res/Configuration;)V`；
   - **19 项运行时反射映射**（对照 `docs/PORTING-GUIDE.md` 第 3.3 节逐一核对 `LauncherAppWidgetInfo`、`ItemInfo`、`CellLayout$LayoutParams`、`LauncherImpl`、`Workspace`、`CellLayout`、`BaseActivity` 的真实符号名）；
   - 如我提供了 `dumpsys-appwidget.txt` / `dumpsys-window.txt`，同步核对原厂天气/导航/媒体/车管家 Widget 包名以及底栏 dp 高度。
3. **输出一份清晰的《适配差异分析报告》**，说明每一项是「直接复用 820A」「直接复用 E03」还是「需要新增映射/分支」。

#### 阶段 3：最小侵入式代码改造
1. 新增 `targets/<target_id>.env`：
   - 设置独立的 `OEM_TARGET`、`OEM_FIRMWARE_VER`、`OEM_DISPLAY_NAME`、`OEM_HOOK_PROFILE`、`OEM_DOCK_HEIGHT_DP`、`OEM_APK_DEFAULT`（并将 `OEM_UPDATE_PREFIX` 设为独立隔离值）；
   - **安全隔离**：将 `OEM_DOCK_RRO_*`、`OEM_SYSTEMUI_PLUGIN_*`、`OEM_MEDIACENTER_*` 全部置空/设为 `0`，避免误安装官方 820A-753 / E03-521 专用的闭源系统插件。
2. 更新 `OemTargetProfile.kt`（展示名、类名、Widget 槽位包名映射）。
3. 更新 `tools/build-oem-enhanced-launcher.sh`（新增对应的 `layout_overrides`、`OEM_HOOK_PROFILE` 分支或放行校验；修复新固件特有的 Smali 锚点差异）。
4. 更新 `OemCardEnhancer.kt`（在 `readFieldAny` / `writeIntFieldAny` / `findMethodAny` 中**追加**新固件的混淆名，以及核对 `targetId` 分支）。
5. 排查 `PlatformProfile.kt`、`AdaptapiTpms.kt`、`AdaptapiInputHub.kt`、`OfficialMediaBridge.kt`、`ClusterThemeService.kt`、`OemAppDockBackdrop.kt`、`OemPluginInstaller.kt`、`SettingsOverlay.kt`，确保新 `targetId` 行为安全且不会被误判为官方不支持的插件通道。

#### 阶段 4：构建与校验
1. 若本机已具备构建工具链与签名密钥，执行：
   `bash tools/build-oem-enhanced-launcher.sh --target <target_id> --channel preview --oem-apk <我的原厂APK路径> --out dist/test-<target_id>.apk`
2. 解决所有编译、Smali 回编或签名报错；用 `apksigner verify` 或 `aapt2 dump xmltree` 核对产物中 `com.cardesk.oem.target`、`versionCode`、`configChanges` 和签名指纹。
3. 汇总全部修改文件清单、实车安装命令、日志排查命令及一键回退救砖命令。

---

### 【严格红线（必须遵守）】
1. **绝不破坏现有 `820a` 与 `e03` 目标**：所有改动必须向后兼容，不得删除或覆盖 820A / E03 原有反射候选名与钩子分支。
2. **绝不硬编猜测符号**：每个 Smali 锚点和反射字段/方法名必须来自反编译实证。
3. **绝不启用不匹配的闭源系统插件**：不得将官方 820A-753 或 E03-521 的 `XCSystemUIPlugin` / `MediaCenter` / `AIXiaokaGUI` 推送给新适配版本。
4. **保持仓库干净**：不要把反编译临时目录或原厂闭源 APK 纳入 Git 跟踪。
````

---

### 附：实车装包后出问题的二轮排查提示词

如果装到车机后出现崩溃、白屏、卡片没替换或按钮异常，先抓取日志保存为 `crash.log`（`adb logcat -d > crash.log`），然后把下面这段发给同一个 AI：

```markdown
我已将你构建的 `dist/test-<target_id>.apk` 安装到目标车机，实测遇到以下问题：
- 现象描述：<例如：冷启动正常，但长按卡片进入编辑模式崩溃 / 日夜切换后首页空白 / 导航卡片未变成画中画>
- 日志文件：`crash.log`（已放在本地）

请你：
1. 读取 `crash.log`，重点分析 `AndroidRuntime`、`FATAL`、`OemCardEnhancer`、`ClassCastException`、`NoSuchFieldException`、`NoSuchMethodException` 相关堆栈；
2. 结合我原厂 APK 的反编译 Smali 定位根因，不要盲猜；
3. 给出最小修复补丁并重新执行 `build-oem-enhanced-launcher.sh --target <target_id>` 验证通过。
```
