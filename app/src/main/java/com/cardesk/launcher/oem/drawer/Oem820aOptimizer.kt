package com.cardesk.launcher.oem.drawer

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File

/**
 * 820A 车机一键优化引擎（融合 jimu-download 白名单垃圾清理 + `DISABLED_USER` 强停机制 + 820A 分级精简清单）。
 *
 * 风险分级：
 * - [OptTier.SAFE]：与核心车控/导航/互联无关的高负载冗余常驻包，默认勾选；
 * - [OptTier.OPTIONAL]：有明确外部功能依赖（如华为 HiCar / 原厂行车记录仪），默认不勾选并标注风险提示；
 * - 高通底层通信/加密包（CNEService / dynamicddsservice / fidocryptoservice）与核心桌面/系统UI包
 *   被显式排除，避免网络或安全异常。
 */
object Oem820aOptimizer {

    enum class OptTier(val label: String) {
        SAFE("安全精简（推荐）"),
        OPTIONAL("按需禁用（注意功能依赖）"),
    }

    data class OptPackageSpec(
        val pkg: String,
        val title: String,
        val desc: String,
        val tier: OptTier,
        val warning: String? = null,
    )

    data class OptPackageStatus(
        val spec: OptPackageSpec,
        val installed: Boolean,
        val enabled: Boolean,
    )

    data class JunkScanResult(
        val totalBytes: Long,
        val fileCount: Int,
        val categoryBytes: Map<String, Long>,
    )

    data class OptimizeReport(
        val disabledCount: Int,
        val skippedCount: Int,
        val failedPkgs: List<String>,
        val freedBytes: Long,
        val deletedFiles: Int,
    )

    data class RestoreReport(
        val enabledCount: Int,
        val failedPkgs: List<String>,
    )

    /** 高风险底层通信/安全包及行车安全核心包（如 360 全景/倒车影像），绝不允许纳入一键禁用。 */
    private val EXCLUDED_HIGH_RISK = setOf(
        "com.quicinc.cne.CNEService",
        "com.qualcomm.qti.dynamicddsservice",
        "com.qualcomm.qti.auth.fidocryptoservice",
        "com.ecarx.parking",
    )

    /** 若旧版一键优化曾误禁行车安全核心包（com.ecarx.parking = 360 全景/倒车影像），自动恢复启用。 */
    private val SAFETY_CRITICAL_AUTO_RESTORE = setOf(
        "com.ecarx.parking",
    )

    /** 820A 分级精简包清单（高通通信/加密底层包已剔除）。 */
    val PACKAGE_SPECS: List<OptPackageSpec> = listOf(
        // ---------- 安全精简（默认勾选） ----------
        OptPackageSpec(
            pkg = "com.qihoo360.vehiclesafe",
            title = "360 车机安全卫士",
            desc = "后台常驻扫描占用 CPU/内存，禁用可明显降低开机卡顿",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "com.tencent.wecarflow",
            title = "腾讯车联流 / 爱趣听组件",
            desc = "腾讯生态后台聚合服务，常驻内存较高",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "com.ecarx.appstore",
            title = "原厂应用商店",
            desc = "后台检测更新与推送，不用原厂商店可安全禁用",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "com.chima.vulcan",
            title = "车机云端扩展组件 (ChiMaster)",
            desc = "非核心策略守护进程，后台保活消耗内存",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "ecarx.violationinquiry",
            title = "违章查询",
            desc = "低频查询应用，禁用减少后台唤醒",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "com.lge.lgfotamanager",
            title = "FOTA 升级管理",
            desc = "后台轮询官方 FOTA 升级包（需要官方升级时可一键恢复）",
            tier = OptTier.SAFE,
        ),
        OptPackageSpec(
            pkg = "ecarx.upgrade",
            title = "原厂系统升级服务",
            desc = "后台检查系统升级与收集诊断日志（需要官方升级时可一键恢复）",
            tier = OptTier.SAFE,
        ),

        // ---------- 按需禁用（默认不勾选，显式提示依赖） ----------
        OptPackageSpec(
            pkg = "com.ecarx.smartcloud",
            title = "原厂天气与智慧云服务",
            desc = "包含原厂天气页面与桌面天气组件",
            tier = OptTier.OPTIONAL,
            warning = "禁用后原厂天气与语音查天气不可用",
        ),
        OptPackageSpec(
            pkg = "com.huawei.dmsdpdevice",
            title = "华为 HiCar 分布式设备服务",
            desc = "华为 HiCar 车机互联核心后台进程",
            tier = OptTier.OPTIONAL,
            warning = "使用华为 HiCar 互联请勿禁用",
        ),
        OptPackageSpec(
            pkg = "com.huawei.nearby",
            title = "华为 HiCar 附近发现服务",
            desc = "华为 HiCar 蓝牙/Wi-Fi 自动发现与无感连接依赖",
            tier = OptTier.OPTIONAL,
            warning = "使用华为 HiCar 互联请勿禁用",
        ),
        OptPackageSpec(
            pkg = "com.huawei.hiviewlite",
            title = "华为 HiView 诊断服务",
            desc = "华为互联日志与诊断采集组件",
            tier = OptTier.OPTIONAL,
            warning = "使用华为 HiCar 互联建议保留",
        ),
        OptPackageSpec(
            pkg = "com.hikvision.dashcamserver",
            title = "海康行车记录仪后台服务",
            desc = "原厂行车记录仪（DVR）视频录制与回放服务",
            tier = OptTier.OPTIONAL,
            warning = "装有原厂行车记录仪请勿禁用",
        ),
    )

    /** 判断某包是否允许由一键优化禁用（双重防线：排除高风险通信包 + 排除核心保命包）。 */
    fun isAllowedToOptimize(pkg: String, selfPkg: String): Boolean {
        if (pkg.isBlank()) return false
        if (pkg in EXCLUDED_HIGH_RISK) return false
        if (OemDrawerCatalog.isProtectedFromDisable(pkg, selfPkg)) return false
        return true
    }

    /** 返回默认勾选集合（仅 [OptTier.SAFE] 且当前已安装未禁用的包）。 */
    fun defaultSelectedPackages(statuses: List<OptPackageStatus>): Set<String> =
        statuses
            .filter { it.spec.tier == OptTier.SAFE && it.installed && it.enabled }
            .map { it.spec.pkg }
            .toSet()

    /** 扫描清单中所有包在本机的安装与启用状态。 */
    fun scanPackageStatuses(context: Context): List<OptPackageStatus> {
        val pm = context.applicationContext.packageManager
        return PACKAGE_SPECS.map { spec ->
            val info = runCatching {
                pm.getApplicationInfo(spec.pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            }.getOrNull()
            if (info == null) {
                OptPackageStatus(spec, installed = false, enabled = false)
            } else {
                val state = runCatching { pm.getApplicationEnabledSetting(spec.pkg) }
                    .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                val enabled = info.enabled &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                OptPackageStatus(spec, installed = true, enabled = enabled)
            }
        }
    }

    /**
     * 批量禁用选中包（采用 jimu-download `PackageAdminController.disable` 同款路径：
     * `DISABLED_USER` + `forceStopPackage` 避免进程残留），可选同时执行白名单垃圾清理。
     */
    fun applyOptimization(
        context: Context,
        selectedPkgs: Set<String>,
        cleanJunk: Boolean,
    ): OptimizeReport {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        var disabled = 0
        var skipped = 0
        val failed = mutableListOf<String>()

        for (pkg in selectedPkgs) {
            if (!isAllowedToOptimize(pkg, appCtx.packageName)) {
                skipped++
                continue
            }
            val installed = runCatching {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            }.isSuccess
            if (!installed) {
                skipped++
                continue
            }
            val ok = runCatching {
                val state = pm.getApplicationEnabledSetting(pkg)
                if (state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                ) {
                    pm.setApplicationEnabledSetting(
                        pkg,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                        0,
                    )
                }
                forceStopSilent(appCtx, pkg)
                true
            }.getOrElse { e ->
                Logx.w(LogTags.DRAWER, "一键优化禁用失败: $pkg", e)
                false
            }
            if (ok) disabled++ else failed.add(pkg)
        }

        var freedBytes = 0L
        var deletedFiles = 0
        if (cleanJunk) {
            val cleaned = cleanWhitelistJunk(appCtx)
            freedBytes = cleaned.first
            deletedFiles = cleaned.second
        }

        Logx.i(
            LogTags.DRAWER,
            "执行 820A 一键优化完成",
            "disabled" to disabled,
            "skipped" to skipped,
            "failed" to failed.size,
            "freedBytes" to freedBytes,
        )
        return OptimizeReport(disabled, skipped, failed, freedBytes, deletedFiles)
    }

    /**
     * 自愈恢复：若行车安全核心包（如 `com.ecarx.parking` 360 全景/倒车影像）曾被旧版一键优化设为
     * `DISABLED_USER`，自动恢复为 `COMPONENT_ENABLED_STATE_DEFAULT`。
     */
    fun ensureSafetyCriticalEnabled(context: Context): Int {
        val pm = context.applicationContext.packageManager
        var restored = 0
        for (pkg in SAFETY_CRITICAL_AUTO_RESTORE) {
            runCatching {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
                val state = pm.getApplicationEnabledSetting(pkg)
                if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                ) {
                    pm.setApplicationEnabledSetting(
                        pkg,
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                        0,
                    )
                    restored++
                    Logx.i(LogTags.DRAWER, "自动恢复行车安全核心包", "pkg" to pkg)
                }
            }
        }
        return restored
    }

    /** 一键恢复清单中所有已禁用的包到 `COMPONENT_ENABLED_STATE_DEFAULT`。 */
    fun restoreAllOptimized(context: Context): RestoreReport {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        var enabled = ensureSafetyCriticalEnabled(appCtx)
        val failed = mutableListOf<String>()

        for (spec in PACKAGE_SPECS) {
            val info = runCatching {
                pm.getApplicationInfo(spec.pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            }.getOrNull() ?: continue
            val state = runCatching { pm.getApplicationEnabledSetting(spec.pkg) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val isDisabled = !info.enabled ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
            if (!isDisabled) continue

            val ok = runCatching {
                pm.setApplicationEnabledSetting(
                    spec.pkg,
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    0,
                )
                true
            }.getOrElse { e ->
                Logx.w(LogTags.DRAWER, "一键恢复失败: ${spec.pkg}", e)
                false
            }
            if (ok) enabled++ else failed.add(spec.pkg)
        }

        Logx.i(LogTags.DRAWER, "一键恢复优化项完成", "enabled" to enabled, "failed" to failed.size)
        return RestoreReport(enabled, failed)
    }

    /** 反射强行停止目标包进程（对齐 jimu-download `PackageAdminController.forceStop`）。 */
    fun forceStopSilent(context: Context, pkg: String) {
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val m = ActivityManager::class.java.getMethod("forceStopPackage", String::class.java)
            m.invoke(am, pkg)
        }
    }

    // ==================== 白名单垃圾清理（移植自 jimu-download JunkCatalog） ====================

    /** 与 `jimu-download` `JunkCatalog.isUpgradeDiagJunk` 同规则，仅匹配诊断残片。 */
    internal fun isUpgradeDiagJunk(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name.startsWith("diag-work-") || name.startsWith("diag-bundle-")) return true
        if (name == "logcat.full.tmp" || name.endsWith(".hdr")) return true
        return name.startsWith("diag-") && (name.endsWith(".tmp") || name.endsWith(".zip"))
    }

    private fun resolveWhitelistTargets(context: Context): Map<String, List<File>> {
        @Suppress("DEPRECATION")
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val androidData = extRoot?.let { File(it, "Android/data") }
        val publicDownload = extRoot?.let { File(it, Environment.DIRECTORY_DOWNLOADS) }

        val apkResidue = mutableListOf<File>()
        if (androidData != null) {
            apkResidue.add(File(androidData, "com.uestcit.download/files/downloads"))
            apkResidue.add(File(androidData, "ecarx.upgrade/files/downloads"))
        }

        val downloadResidue = mutableListOf<File>()
        publicDownload?.listFiles()?.forEach { f ->
            val n = f.name
            if (n.startsWith("uestcit-download-") ||
                (n.startsWith("autotask_") && n.endsWith(".json")) ||
                n == "dvr-probe-result.txt"
            ) {
                downloadResidue.add(f)
            }
        }

        val otaDiag = mutableListOf<File>()
        val upgradeCacheDirs = listOfNotNull(
            androidData?.let { File(it, "ecarx.upgrade/cache") },
            File("/data/user/0/ecarx.upgrade/cache"),
        )
        for (dir in upgradeCacheDirs) {
            otaDiag.add(File(dir, "amapauto9-patch"))
            dir.listFiles()?.forEach { child ->
                if (isUpgradeDiagJunk(child.name)) otaDiag.add(child)
            }
        }

        val mediaCache = mutableListOf<File>()
        if (androidData != null) {
            mediaCache.add(File(androidData, "ecarx.xsf.mediacenter/cache/session_artwork"))
            mediaCache.add(File(androidData, "ecarx.xsf.mediacenter/cache/GlideImageCache"))
            mediaCache.add(File(androidData, "com.uestcit.jimu.dvrprobe/files/dvr-probe-result.txt"))
        }
        if (extRoot != null) {
            mediaCache.add(File(extRoot, "Music/mediacenter/images"))
        }

        // 硬拒绝任何高德地图离线数据、桌面配置、壁纸目录
        return mapOf(
            "APK 安装残片" to apkResidue,
            "下载目录残片" to downloadResidue,
            "OTA 诊断日志" to otaDiag,
            "媒体可再生缓存" to mediaCache,
        )
    }

    /** 扫描白名单可清理体积（只读，不删除文件）。 */
    fun scanWhitelistJunk(context: Context): JunkScanResult {
        val targets = resolveWhitelistTargets(context.applicationContext)
        val catBytes = LinkedHashMap<String, Long>()
        var total = 0L
        var count = 0
        for ((cat, files) in targets) {
            var sum = 0L
            for (f in files) {
                val (b, c) = measurePath(f)
                sum += b
                count += c
            }
            catBytes[cat] = sum
            total += sum
        }
        return JunkScanResult(total, count, catBytes)
    }

    private fun cleanWhitelistJunk(context: Context): Pair<Long, Int> {
        val targets = resolveWhitelistTargets(context.applicationContext)
        var freed = 0L
        var deleted = 0
        for ((_, files) in targets) {
            for (f in files) {
                val (b, c) = deletePathSafe(f)
                freed += b
                deleted += c
            }
        }
        return freed to deleted
    }

    private fun measurePath(f: File): Pair<Long, Int> {
        if (!f.exists()) return 0L to 0
        if (f.isFile) return f.length().coerceAtLeast(0L) to 1
        var bytes = 0L
        var files = 0
        val children = f.listFiles() ?: return 0L to 0
        for (child in children) {
            val (b, c) = measurePath(child)
            bytes += b
            files += c
        }
        return bytes to files
    }

    private fun deletePathSafe(f: File): Pair<Long, Int> {
        if (!f.exists()) return 0L to 0
        if (f.isFile) {
            val len = f.length().coerceAtLeast(0L)
            return if (runCatching { f.delete() }.getOrDefault(false)) len to 1 else 0L to 0
        }
        var bytes = 0L
        var count = 0
        val children = f.listFiles() ?: return 0L to 0
        for (child in children) {
            val (b, c) = deletePathSafe(child)
            bytes += b
            count += c
        }
        return bytes to count
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1024L * 1024L * 1024L -> String.format("%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024L * 1024L -> String.format("%.1f MB", b / (1024.0 * 1024.0))
            b >= 1024L -> String.format("%.0f KB", b / 1024.0)
            else -> "$b B"
        }
    }
}
