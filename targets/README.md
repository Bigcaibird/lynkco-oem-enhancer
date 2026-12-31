# 多车机原厂桌面适配配置（`targets/`）

本项目通过 `targets/<target>.env` 将**车机平台差异**与**核心增强引擎**解耦，每个车机型号拥有独立的：
- 原厂桌面底座 APK（`OEM_APK_DEFAULT`）与包名（`OEM_PACKAGE`）
- Smali 注入策略（`OEM_HOOK_PROFILE`）
- 底部 Dock 高度与配套插件配置（`OEM_DOCK_HEIGHT_DP` / `OEM_SYSTEMUI_PLUGIN_*` / `OEM_MEDIACENTER_*`）

## 官方维护目标

| Target ID | 车型 / 系统 | 状态 |
|---|---|---|
| `820a` | 领克 820A（753 / AAOS 9 / API 28） | ✅ 官方维护 |
| `e03` | 领克 E03（521 / AAOS 10 / API 29） | ✅ 官方维护 |

> 需要适配**其他车机或固件版本**？请查看完整的 [跨版本自行适配开发指南（含 AI 自动适配提示词）](../docs/PORTING-GUIDE.md)。

## 接入新车型 / 新固件概览

1. **校验签名与放入原厂桌面 APK**：确认目标车机使用公开 AOSP platform 签名（车厂私钥固件无法覆盖安装及获取车控权限），提取原厂桌面放到 `oem-apks/<target>/base.apk`（或构建时传 `--oem-apk <路径>`）。
2. **新增 `targets/<target>.env`**：配置 `OEM_TARGET`、`OEM_PACKAGE`、`OEM_HOOK_PROFILE`、`OEM_DOCK_HEIGHT_DP` 与 `OEM_APK_DEFAULT`（初次适配将系统插件项置空/清零）。
3. **补全运行时与 Smali 钩子**：
   - 运行时槽位映射：在 [OemTargetProfile.kt](../app/src/main/java/com/cardesk/launcher/oem/OemTargetProfile.kt) 中配置车型展示名、类名与原厂 Widget 包名；
   - 反射符号映射：对照反编译 Smali 在 [OemCardEnhancer.kt](../app/src/main/java/com/cardesk/launcher/oem/OemCardEnhancer.kt) 中追加新固件的混淆字段/方法名；
   - Smali 钩子：在 [build-oem-enhanced-launcher.sh](../tools/build-oem-enhanced-launcher.sh) 中复用或新增 `OEM_HOOK_PROFILE` 分支。
4. **本地构建打包**：
   ```bash
   bash tools/build-oem-enhanced-launcher.sh \
     --target <target> \
     --channel preview \
     --oem-apk oem-apks/<target>/base.apk \
     --out dist/test-<target>.apk
   ```
