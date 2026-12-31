package com.cardesk.launcher.oem.drawer

import com.cardesk.launcher.core.apkstore.ApkEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OemDrawerCloudMatcherTest {

    private fun cloud(
        name: String,
        file: String,
        sha: String = "a".repeat(64),
        pkg: String = "",
        verCode: Long = 0L,
    ) = ApkEntry(
        name = name,
        file = file,
        url = "https://file.chuxi.bid/cardesk/apks/$file",
        size = 10_000_000L,
        sha256 = sha,
        addedAt = "2026-12-30T10:00:00Z",
        packageName = pkg,
        versionCode = verCode,
    )

    @Test
    fun matchesInstalledAndExcludesUninstalledFromOneClickUpdate() {
        val locals = listOf(
            OemDrawerCloudMatcher.LocalAppInfo("com.autonavi.amapauto", "Amap Auto", 750),
            OemDrawerCloudMatcher.LocalAppInfo("com.tencent.qqmusiccar", "QQ Music", 300),
            OemDrawerCloudMatcher.LocalAppInfo("ecarx.launcher3", "LynkScape", 4444),
        )
        val cloudEntries = listOf(
            cloud("高德地图车机版 v7.6", "amap_v7.6.apk", sha = "1".repeat(64)),
            cloud("QQ音乐车机版", "qqmusic_v3.1.apk", sha = "2".repeat(64)),
            cloud("喜马拉雅车机版", "ximalaya.apk", sha = "3".repeat(64)),
        )
        // QQ音乐已装过同 sha256，高德未装过此 sha256，喜马拉雅本地未安装
        val resolved = OemDrawerCloudMatcher.resolveCloudItems(
            cloudEntries = cloudEntries,
            localApps = locals,
            cloudInstalledKeys = setOf("2".repeat(64)),
            selfPkg = "ecarx.launcher3",
        )

        assertEquals(3, resolved.size)
        assertEquals(OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE, resolved[0].state)
        assertEquals("com.autonavi.amapauto", resolved[0].matchedLocal?.pkg)

        assertEquals(OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE, resolved[1].state)
        assertEquals("com.tencent.qqmusiccar", resolved[1].matchedLocal?.pkg)

        assertEquals(OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED, resolved[2].state)
        assertNull(resolved[2].matchedLocal)

        val updatable = OemDrawerCloudMatcher.updatableItems(resolved)
        assertEquals(1, updatable.size)
        assertEquals("高德地图车机版 v7.6", updatable[0].entry.name)
    }

    @Test
    fun versionCodeComparisonRespectsUpToDateLocalApp() {
        val locals = listOf(
            OemDrawerCloudMatcher.LocalAppInfo("com.luna.music", "Soda Music", 500),
        )
        val cloudEntries = listOf(
            cloud("汽水音乐", "soda.apk", sha = "4".repeat(64), pkg = "com.luna.music", verCode = 500),
        )
        val resolved = OemDrawerCloudMatcher.resolveCloudItems(
            cloudEntries = cloudEntries,
            localApps = locals,
            cloudInstalledKeys = emptySet(),
            selfPkg = "ecarx.launcher3",
        )
        assertEquals(OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE, resolved[0].state)
        assertEquals(0, OemDrawerCloudMatcher.updatableItems(resolved).size)
    }

    @Test
    fun targetFilteringIsolates820aAndE03() {
        val items = listOf(
            cloud("820A 媒体中心", "mediacenter_v1f_820a.apk"),
            cloud("E03 Dock 玻璃插件", "oem-dock-glass-overlay-e03.apk"),
            cloud("通用高德", "amap_common.apk"),
        )
        assertEquals(listOf("820A 媒体中心", "通用高德"), OemDrawerCloudMatcher.filterForTarget(items, "820a").map { it.name })
        assertEquals(listOf("E03 Dock 玻璃插件", "通用高德"), OemDrawerCloudMatcher.filterForTarget(items, "e03").map { it.name })
    }
}
