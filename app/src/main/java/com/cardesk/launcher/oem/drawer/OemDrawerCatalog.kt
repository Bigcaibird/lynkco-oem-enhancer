package com.cardesk.launcher.oem.drawer

import java.nio.charset.Charset
import java.util.Locale

/**
 * 增强应用抽屉分类（方案 B 左侧侧边栏，含「系统」与「已禁用」）。
 */
enum class DrawerCategory(val id: String, val label: String, val icon: String) {
    ALL("all", "全部应用", "⊞"),
    RECENT("recent", "最近使用", "🕒"),
    NAV("nav", "导航出行", "🧭"),
    MEDIA("media", "影音娱乐", "♪"),
    TOOLS("tools", "实用工具", "🧰"),
    SYSTEM("system", "系统", "⚙"),
    HIDDEN("hidden", "已隐藏", "👁"),
    DISABLED("disabled", "已禁用", "⊘"),
    CLOUD("cloud", "云端应用", "☁"),
}

/** 顶部字母分段快筛胶囊。 */
enum class LetterBucket(val label: String, val range: CharRange?) {
    ALL("全部", null),
    A_G("A–G", 'A'..'G'),
    H_N("H–N", 'H'..'N'),
    O_T("O–T", 'O'..'T'),
    U_Z("U–Z", 'U'..'Z');

    fun matches(firstLetter: Char): Boolean {
        val r = range ?: return true
        return firstLetter in r
    }
}

/** 抽屉中的单条应用模型（纯数据，便于 JVM 单测）。 */
data class DrawerAppEntry(
    val pkg: String,
    val activityName: String,
    val label: String,
    val category: DrawerCategory,
    val isSystemApp: Boolean,
    val enabled: Boolean,
    val pinned: Boolean = false,
    val hidden: Boolean = false,
    val recentIndex: Int = -1,
    val pinyinInitials: String = OemDrawerCatalog.pinyinInitials(label),
    val firstLetter: Char = OemDrawerCatalog.firstLetterOf(label),
)

/**
 * 增强应用抽屉核心逻辑引擎（纯 Kotlin，无 Android View 依赖）：
 * - 智能分类（导航出行 / 影音娱乐 / 实用工具 / 系统）
 * - GBK 一级汉字全量拼音首字母提取与搜索匹配
 * - 置顶、隐藏、已禁用、最近使用、字母分段与自定义排序计算
 * - 核心系统包防误禁保护
 */
object OemDrawerCatalog {

    private val GBK: Charset = runCatching { Charset.forName("GBK") }.getOrElse { Charsets.UTF_8 }

    // GB2312 一级汉字 23 个拼音首字母区位边界（无 I/U/V）
    private val PINYIN_BOUNDS = intArrayOf(
        1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787,
        3106, 3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086,
        4390, 4558, 4684, 4925, 5249, 5590,
    )
    private const val PINYIN_LETTERS = "ABCDEFGHJKLMNOPQRSTWXYZ"

    /** 不可禁用的车机核心保命包前缀/精确包名，防止误禁导致黑屏、无法操作或 360 全景/倒车影像失效。 */
    private val PROTECTED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "ecarx.launcher3",
        "com.ecarx.systemui.plugin",
        "com.android.car",
        "com.ecarx.parking",
    )

    fun isProtectedFromDisable(pkg: String, selfPkg: String): Boolean =
        pkg == selfPkg || pkg in PROTECTED_PACKAGES

    /** 提取字符串的拼音首字母串（支持中英混排，如 `"QQ音乐"` → `"QQYY"`，`"高德地图"` → `"GDDT"`）。 */
    fun pinyinInitials(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch in 'A'..'Z' -> sb.append(ch)
                ch in 'a'..'z' -> sb.append(ch.uppercaseChar())
                ch in '0'..'9' -> sb.append(ch)
                ch.code >= 0x4E00 && ch.code <= 0x9FFF -> {
                    val letter = hanziInitial(ch)
                    if (letter != null) sb.append(letter)
                }
            }
        }
        return sb.toString()
    }

    /** 取首个可用于 A–Z 分组的字母（无字母时返回 `#`）。 */
    fun firstLetterOf(text: String): Char {
        val initials = pinyinInitials(text)
        for (ch in initials) {
            if (ch in 'A'..'Z') return ch
        }
        return '#'
    }

    /** 常见应用名中属于 GB2312 二级/扩展区或多音字的汉字首字母补充表。 */
    private val EXTRA_HANZI_INITIALS = mapOf(
        '乐' to 'Y', '哔' to 'B', '哩' to 'L', '咔' to 'K', '咪' to 'M', '咕' to 'G',
        '蜻' to 'Q', '蜓' to 'T', '氪' to 'K', '炫' to 'X', '魅' to 'M',
        '讯' to 'X', '咚' to 'D', '哒' to 'D', '呗' to 'B', '吒' to 'Z',
    )

    private fun hanziInitial(ch: Char): Char? {
        EXTRA_HANZI_INITIALS[ch]?.let { return it }
        val bytes = ch.toString().toByteArray(GBK)
        if (bytes.size != 2) return null
        val b1 = (bytes[0].toInt() and 0xFF) - 0xA0
        val b2 = (bytes[1].toInt() and 0xFF) - 0xA0
        if (b1 < 16 || b1 > 55) return null
        val code = b1 * 100 + b2
        for (i in 0 until PINYIN_LETTERS.length) {
            if (code >= PINYIN_BOUNDS[i] && code < PINYIN_BOUNDS[i + 1]) {
                return PINYIN_LETTERS[i]
            }
        }
        return null
    }

    /** 智能归类应用到「导航出行 / 影音娱乐 / 实用工具 / 系统」。 */
    fun classifyCategory(pkg: String, label: String, isSystemApp: Boolean): DrawerCategory {
        val p = pkg.lowercase(Locale.ROOT)
        val l = label.lowercase(Locale.ROOT)

        // 1. 导航出行（高德/百度/腾讯地图/CarLink/微信/蓝牙电话等）
        if (p.contains("autonavi") || p.contains("amap") || p.contains("baidumap") ||
            p.contains("tencent.map") || p.contains("carlink") || p.contains("carlife") ||
            p.contains("hicar") || p.contains("wechat") || p.contains("tencent.mm") ||
            p.contains("dialer") || p.contains("phone") || p.contains("btphone") ||
            l.contains("地图") || l.contains("导航") || l.contains("电话") || l.contains("互联")
        ) {
            return DrawerCategory.NAV
        }

        // 2. 影音娱乐（音乐/视频/电台/有声书）
        if (p.contains("music") || p.contains("netease.cloudmusic") || p.contains("kugou") ||
            p.contains("kuwo") || p.contains("bilibili") || p.contains("douyin") ||
            p.contains("aweme") || p.contains("qiyi") || p.contains("youku") ||
            p.contains("qqlive") || p.contains("ximalaya") || p.contains("luna") ||
            p.contains("spotify") || p.contains("radio") || p.contains("mediacenter") ||
            p.contains("video") || p.contains("audio") || p.contains("podcast") ||
            l.contains("音乐") || l.contains("视频") || l.contains("电台") || l.contains("收音机") ||
            l.contains("哔哩") || l.contains("抖音") || l.contains("爱奇艺") || l.contains("喜马拉雅")
        ) {
            return DrawerCategory.MEDIA
        }

        // 3. 系统应用（车机原厂系统模块、Android 系统包或系统签名预装）
        if (isSystemApp || p.startsWith("com.android.") || p.startsWith("android.") ||
            p.startsWith("com.ecarx.") || p.startsWith("ecarx.") ||
            p.startsWith("com.geely.") || p.startsWith("com.lynkco.") ||
            l.contains("设置") || l.contains("车辆") || l.contains("全景") || l.contains("记录仪") ||
            l.contains("空调") || l.contains("系统")
        ) {
            return DrawerCategory.SYSTEM
        }

        return DrawerCategory.TOOLS
    }

    /** 计算左侧侧边栏 8 个分类的实时徽标计数。 */
    fun categoryCounts(entries: List<DrawerAppEntry>): Map<DrawerCategory, Int> {
        val visibleEnabled = entries.filter { it.enabled && !it.hidden }
        val map = LinkedHashMap<DrawerCategory, Int>(8)
        map[DrawerCategory.ALL] = visibleEnabled.size
        map[DrawerCategory.RECENT] = visibleEnabled.count { it.recentIndex >= 0 }
        map[DrawerCategory.NAV] = visibleEnabled.count { it.category == DrawerCategory.NAV }
        map[DrawerCategory.MEDIA] = visibleEnabled.count { it.category == DrawerCategory.MEDIA }
        map[DrawerCategory.TOOLS] = visibleEnabled.count { it.category == DrawerCategory.TOOLS }
        map[DrawerCategory.SYSTEM] = visibleEnabled.count { it.category == DrawerCategory.SYSTEM }
        map[DrawerCategory.HIDDEN] = entries.count { it.enabled && it.hidden }
        map[DrawerCategory.DISABLED] = entries.count { !it.enabled }
        return map
    }

    /** 按分类、字母分段、搜索词、置顶与自定义顺序过滤并排序。 */
    fun filterAndSort(
        entries: List<DrawerAppEntry>,
        category: DrawerCategory,
        letterBucket: LetterBucket,
        query: String,
        pinnedOrder: List<String>,
        customOrder: List<String>,
    ): List<DrawerAppEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        val qUpper = q.uppercase(Locale.ROOT)

        val byCategory = when (category) {
            DrawerCategory.ALL -> entries.filter { it.enabled && !it.hidden }
            DrawerCategory.RECENT -> entries.filter { it.enabled && !it.hidden && it.recentIndex >= 0 }
            DrawerCategory.HIDDEN -> entries.filter { it.enabled && it.hidden }
            DrawerCategory.DISABLED -> entries.filter { !it.enabled }
            else -> entries.filter { it.enabled && !it.hidden && it.category == category }
        }

        val filtered = byCategory.filter { item ->
            val matchBucket = letterBucket.matches(item.firstLetter)
            val matchQuery = if (q.isEmpty()) {
                true
            } else {
                item.label.lowercase(Locale.ROOT).contains(q) ||
                    item.pkg.lowercase(Locale.ROOT).contains(q) ||
                    item.pinyinInitials.contains(qUpper)
            }
            matchBucket && matchQuery
        }

        if (category == DrawerCategory.RECENT) {
            return filtered.sortedBy { it.recentIndex }
        }

        val pinIndex = HashMap<String, Int>(pinnedOrder.size)
        pinnedOrder.forEachIndexed { i, pkg -> pinIndex[pkg] = i }
        val orderIndex = HashMap<String, Int>(customOrder.size)
        customOrder.forEachIndexed { i, pkg -> orderIndex[pkg] = i }

        return filtered.sortedWith(
            compareBy<DrawerAppEntry>(
                { if (it.pinned) 0 else 1 },
                { pinIndex[it.pkg] ?: Int.MAX_VALUE },
                { orderIndex[it.pkg] ?: Int.MAX_VALUE },
                { if (it.firstLetter == '#') 'Z' + 1 else it.firstLetter },
                { it.label },
            ),
        )
    }

    /** 在自定义排序表中将指定包名左移/右移一格（用于排序模式点击 ◀ / ▶）。 */
    fun movePackageInOrder(
        visiblePkgs: List<String>,
        existingCustomOrder: List<String>,
        pkg: String,
        delta: Int,
    ): List<String> {
        val merged = LinkedHashSet<String>()
        merged.addAll(visiblePkgs)
        merged.addAll(existingCustomOrder)
        val list = merged.toMutableList()
        val idx = list.indexOf(pkg)
        if (idx < 0) return list
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return list
        val removed = list.removeAt(idx)
        list.add(target, removed)
        return list
    }
}
