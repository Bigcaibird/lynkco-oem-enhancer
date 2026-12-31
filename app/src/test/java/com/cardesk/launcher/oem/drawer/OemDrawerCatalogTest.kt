package com.cardesk.launcher.oem.drawer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 方案 B 增强应用抽屉目录引擎单元测试：
 * 1. 左侧 8 分类完整包含「系统」与「已禁用」，实时计数准确；
 * 2. 汉字拼音首字母与中英混排搜索准确（高德地图→GDDT，QQ音乐→QQYY）；
 * 3. 置顶优先、字母分段快筛、隐藏/禁用隔离、自定义排序移动与核心保命包防误禁保护。
 */
class OemDrawerCatalogTest {

    private fun sampleEntries(): List<DrawerAppEntry> = listOf(
        DrawerAppEntry("com.autonavi.amapauto", "", "高德地图", DrawerCategory.NAV, false, enabled = true, pinned = true, recentIndex = 0),
        DrawerAppEntry("com.tencent.qqmusiccar", "", "QQ音乐", DrawerCategory.MEDIA, false, enabled = true, pinned = false, recentIndex = 1),
        DrawerAppEntry("tv.danmaku.bili", "", "哔哩哔哩", DrawerCategory.MEDIA, false, enabled = true),
        DrawerAppEntry("com.android.settings", "", "系统设置", DrawerCategory.SYSTEM, true, enabled = true),
        DrawerAppEntry("com.example.hidden", "", "测试隐藏应用", DrawerCategory.TOOLS, false, enabled = true, hidden = true),
        DrawerAppEntry("com.example.disabled", "", "已禁用测试", DrawerCategory.TOOLS, false, enabled = false),
    )

    @Test
    fun pinyinInitialsAndSearchWorkForChineseAndMixedNames() {
        assertEquals("GDDT", OemDrawerCatalog.pinyinInitials("高德地图"))
        assertEquals("QQYY", OemDrawerCatalog.pinyinInitials("QQ音乐"))
        assertEquals("BLBL", OemDrawerCatalog.pinyinInitials("哔哩哔哩"))
        assertEquals('G', OemDrawerCatalog.firstLetterOf("高德地图"))
        assertEquals('Q', OemDrawerCatalog.firstLetterOf("QQ音乐"))
    }

    @Test
    fun categoryCountsIncludeSystemAndDisabledSeparately() {
        val counts = OemDrawerCatalog.categoryCounts(sampleEntries())
        assertEquals(4, counts[DrawerCategory.ALL])
        assertEquals(2, counts[DrawerCategory.RECENT])
        assertEquals(1, counts[DrawerCategory.NAV])
        assertEquals(2, counts[DrawerCategory.MEDIA])
        assertEquals(0, counts[DrawerCategory.TOOLS])
        assertEquals(1, counts[DrawerCategory.SYSTEM])
        assertEquals(1, counts[DrawerCategory.HIDDEN])
        assertEquals(1, counts[DrawerCategory.DISABLED])
    }

    @Test
    fun filterAndSortRespectsPinnedSearchBucketsAndDisabledIsolation() {
        val entries = sampleEntries()

        // 拼音首字母搜索
        val byPinyin = OemDrawerCatalog.filterAndSort(entries, DrawerCategory.ALL, LetterBucket.ALL, "gddt", listOf("com.autonavi.amapauto"), emptyList())
        assertEquals(listOf("com.autonavi.amapauto"), byPinyin.map { it.pkg })

        // 字母分段 A-G 应命中 B(哔哩哔哩) 与 G(高德地图)，且置顶的高德排第一
        val ag = OemDrawerCatalog.filterAndSort(entries, DrawerCategory.ALL, LetterBucket.A_G, "", listOf("com.autonavi.amapauto"), emptyList())
        assertEquals(listOf("com.autonavi.amapauto", "tv.danmaku.bili"), ag.map { it.pkg })

        // 已禁用分类只展示被禁用的应用
        val disabled = OemDrawerCatalog.filterAndSort(entries, DrawerCategory.DISABLED, LetterBucket.ALL, "", emptyList(), emptyList())
        assertEquals(listOf("com.example.disabled"), disabled.map { it.pkg })

        // 系统分类展示系统应用
        val system = OemDrawerCatalog.filterAndSort(entries, DrawerCategory.SYSTEM, LetterBucket.ALL, "", emptyList(), emptyList())
        assertEquals(listOf("com.android.settings"), system.map { it.pkg })
    }

    @Test
    fun movePackageInOrderAndDisableProtectionWork() {
        val moved = OemDrawerCatalog.movePackageInOrder(listOf("a", "b", "c"), emptyList(), "b", -1)
        assertEquals(listOf("b", "a", "c"), moved)

        assertTrue(OemDrawerCatalog.isProtectedFromDisable("ecarx.launcher3", "ecarx.launcher3"))
        assertTrue(OemDrawerCatalog.isProtectedFromDisable("com.android.systemui", "ecarx.launcher3"))
        assertFalse(OemDrawerCatalog.isProtectedFromDisable("tv.danmaku.bili", "ecarx.launcher3"))
    }
}
