package com.cardesk.launcher.oem.drawer

import com.cardesk.launcher.core.apkstore.ApkEntry
import java.util.Locale

/**
 * 应用抽屉「云端应用」本地匹配与一键更新判定引擎（纯 Kotlin，便于 JVM 单测）。
 *
 * 匹配策略（按优先级）：
 * 1. 云端清单显式提供 `packageName` 时直接精确匹配本地包名；
 * 2. 常见车机应用关键词别名映射（高德/QQ音乐/网易云/酷狗/汽水/B站/CarLink/积木/媒体中心/SystemUI 插件等）；
 * 3. 规范化名称（去版本号/空格/后缀）与本地应用名精确或包含匹配。
 *
 * 仅对「本地已安装」且「未安装过当前云端 SHA-256（或云端 versionCode 更高）」的条目判定为 [CloudMatchState.UPDATE_AVAILABLE]，
 * 绝不会在一键更新时批量安装本地不存在的应用。
 */
object OemDrawerCloudMatcher {

    enum class CloudMatchState(val sortOrder: Int, val badge: String) {
        UPDATE_AVAILABLE(0, "可更新"),
        UP_TO_DATE(1, "已是最新"),
        NOT_INSTALLED(2, "未安装"),
    }

    data class LocalAppInfo(
        val pkg: String,
        val label: String,
        val versionCode: Long,
    )

    data class CloudAppItem(
        val entry: ApkEntry,
        val state: CloudMatchState,
        val matchedLocal: LocalAppInfo?,
    )

    /** 常见车机应用关键词 → 候选包名集合（按匹配优先级排列）。 */
    private val KNOWN_ALIAS_PACKAGES: List<Pair<List<String>, List<String>>> = listOf(
        listOf("高德", "amap") to listOf("com.autonavi.amapauto", "com.autonavi.minimap"),
        listOf("qq音乐", "qqmusic") to listOf("com.tencent.qqmusiccar", "com.tencent.qqmusic"),
        listOf("网易云", "netease") to listOf("com.netease.cloudmusic.iot", "com.netease.cloudmusic"),
        listOf("酷狗", "kugou") to listOf("com.kugou.android.auto", "com.kugou.android"),
        listOf("酷我", "kuwo") to listOf("cn.kuwo.kwmusiccar", "cn.kuwo.player"),
        listOf("汽水", "soda") to listOf("com.luna.music"),
        listOf("哔哩", "bilibili", "b站") to listOf("tv.danmaku.bili", "com.bilibili.app.in"),
        listOf("喜马拉雅", "ximalaya") to listOf("com.ximalaya.ting.android.car", "com.ximalaya.ting.android"),
        listOf("carlink", "亿连") to listOf("com.carbit.carlink", "com.ecarx.carlink", "net.easyconn"),
        listOf("积木下载", "jimu-download", "jimudownload") to listOf("com.uestcit.download"),
        listOf("积木音乐", "jimumusic") to listOf("com.uestcit.music", "com.jimu.music"),
        listOf("媒体中心", "mediacenter") to listOf("ecarx.xsf.mediacenter"),
        listOf("systemui", "dock") to listOf("com.ecarx.systemui.plugin"),
        listOf("百度地图", "baidumap") to listOf("com.baidu.BaiduMap.auto", "com.baidu.BaiduMap"),
        listOf("爱奇艺", "iqiyi") to listOf("com.qiyi.video.pad", "com.qiyi.video"),
        listOf("腾讯视频") to listOf("com.tencent.qqlive"),
        listOf("抖音", "douyin") to listOf("com.ss.android.ugc.aweme"),
        listOf("微信", "wechat") to listOf("com.tencent.mm"),
    )

    private val VERSION_SUFFIX_RE = Regex(
        """(?i)(?:[\s._\-()（）\[\]]+(?:v?\d+(?:\.\d+)*|car|auto|pad|tv|arm64|armv7|820a|e03|release|debug|mod|preview|车机版|修改版|精简版|共存版))+"""
    )

    /** 按目标车型（820A / E03）过滤不兼容的云端包（与原设置页 `pageApkStore` 保持一致）。 */
    fun filterForTarget(items: List<ApkEntry>, targetId: String): List<ApkEntry> {
        val t = targetId.lowercase(Locale.ROOT)
        return items.filter { entry ->
            val hay = "${entry.file} ${entry.name} ${entry.url}".lowercase(Locale.ROOT)
            if (t == "e03") {
                !hay.contains("820a") && !hay.contains("753") && !hay.contains("mediacenter_v1f")
            } else {
                !hay.contains("e03") && !hay.contains("oem-dock-glass-overlay")
            }
        }
    }

    /** 计算每个云端条目的本地安装匹配状态，并按「可更新 → 已是最新 → 未安装」排序。 */
    fun resolveCloudItems(
        cloudEntries: List<ApkEntry>,
        localApps: List<LocalAppInfo>,
        cloudInstalledKeys: Set<String>,
        selfPkg: String,
    ): List<CloudAppItem> {
        val byPkg = localApps.associateBy { it.pkg }
        val normalizedLocal = localApps.map { it to normalizeName(it.label) }.filter { it.second.length >= 2 }

        return cloudEntries.map { entry ->
            val matched = findLocalMatch(entry, byPkg, normalizedLocal, selfPkg)
            val key = entry.sha256.ifBlank { entry.file }
            val state = when {
                matched == null -> CloudMatchState.NOT_INSTALLED
                key in cloudInstalledKeys -> CloudMatchState.UP_TO_DATE
                entry.versionCode > 0L && matched.versionCode >= entry.versionCode -> CloudMatchState.UP_TO_DATE
                else -> CloudMatchState.UPDATE_AVAILABLE
            }
            CloudAppItem(entry = entry, state = state, matchedLocal = matched)
        }.sortedBy { it.state.sortOrder }
    }

    /** 返回所有「本地已安装且云端可更新」的条目（供一键更新使用）。 */
    fun updatableItems(items: List<CloudAppItem>): List<CloudAppItem> =
        items.filter { it.state == CloudMatchState.UPDATE_AVAILABLE && it.matchedLocal != null }

    /** 搜索云端应用（支持名称、文件名、包名和拼音首字母）。 */
    fun filterByQuery(items: List<CloudAppItem>, query: String): List<CloudAppItem> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return items
        val qUpper = q.uppercase(Locale.ROOT)
        return items.filter { item ->
            val e = item.entry
            e.name.lowercase(Locale.ROOT).contains(q) ||
                e.file.lowercase(Locale.ROOT).contains(q) ||
                e.packageName.lowercase(Locale.ROOT).contains(q) ||
                (item.matchedLocal?.label?.lowercase(Locale.ROOT)?.contains(q) == true) ||
                OemDrawerCatalog.pinyinInitials(e.name).contains(qUpper)
        }
    }

    private fun findLocalMatch(
        entry: ApkEntry,
        byPkg: Map<String, LocalAppInfo>,
        normalizedLocal: List<Pair<LocalAppInfo, String>>,
        selfPkg: String,
    ): LocalAppInfo? {
        // 1. 显式包名精确匹配（排除桌面自身）
        if (entry.packageName.isNotBlank() && entry.packageName != selfPkg) {
            byPkg[entry.packageName]?.let { return it }
        }

        val hay = "${entry.name} ${entry.file}".lowercase(Locale.ROOT)

        // 2. 常见车机应用别名映射
        for ((keywords, pkgs) in KNOWN_ALIAS_PACKAGES) {
            if (keywords.any { kw -> hay.contains(kw) }) {
                for (pkg in pkgs) {
                    if (pkg != selfPkg) {
                        byPkg[pkg]?.let { return it }
                    }
                }
            }
        }

        // 3. 规范化名称匹配
        val normName = normalizeName(entry.name)
        val normFile = normalizeName(entry.file.removeSuffix(".apk"))
        val candidates = listOf(normName, normFile).filter { it.length >= 2 }.distinct()
        if (candidates.isEmpty()) return null

        // 先精确相等
        for ((local, localNorm) in normalizedLocal) {
            if (local.pkg == selfPkg) continue
            if (candidates.any { it == localNorm }) return local
        }
        // 再安全包含（长度 ≥ 3 防误匹配）
        for ((local, localNorm) in normalizedLocal) {
            if (local.pkg == selfPkg || localNorm.length < 3) continue
            if (candidates.any { it.length >= 3 && (it.contains(localNorm) || localNorm.contains(it)) }) {
                return local
            }
        }
        return null
    }

    internal fun normalizeName(raw: String): String {
        val stripped = VERSION_SUFFIX_RE.replace(raw.trim(), "")
        return stripped
            .lowercase(Locale.ROOT)
            .replace(Regex("[\\s._\\-()（）\\[\\]]+"), "")
    }
}
