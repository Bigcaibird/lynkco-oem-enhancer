# Lynkco OEM Launcher Enhancer (`lynkco-oem-enhancer`)

领克 820A（AAOS 9 / API 28）原厂桌面 `ecarx.launcher3` 定点增强独立工程（与 `cardesk` 仓库完全解耦）。

## 核心能力
- 保留 100% 原厂领克桌面 UI、底部空调 Dock、`:appsvr` 应用抽屉与系统广播；
- **首页统一分栏容器（3×2）**：高德地图真·画中画 | 长按拖动比例调节条（自动持久化）| 全高媒体播放卡片（封面、实时三行歌词、进度与控制）；
- **第 2 屏快捷车控卡**：主/副驾座椅加热通风、最大风挡、360 环影、前后除霜、A/C、内外循环；
- **独立增强设置入口（`LynkScape增强设置`）**：以独立 `classes2.dex` 集成按键增强、方控仪表、自动任务、媒体源、仪表歌词、局域网传输、云端应用、在线更新、氛围灯、360 环影、启停控制、车辆信息、自动热点、ADB 调试、原厂设置、系统诊断、重启车机、诊断日志等增强功能。

## 构建打包
```bash
bash tools/build-oem-enhanced-launcher.sh
```
产物输出至 `dist/ecarx.launcher3-oem-enhanced.apk`（AOSP platform 证书签名，支持 `adb install -r -g` 直接覆盖安装）。
