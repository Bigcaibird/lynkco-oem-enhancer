package com.cardesk.launcher.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 820A 仪表全景差异化主题（科幻 / 极简 / 二次元 / 运动）几何与配置回归测试：
 * 1. 4 套全景新主题均正确注册且 `isPanoramicHud == true`，旧 9 套主题保持兼容；
 * 2. 全部新增前景区域严格遵守 `dim-geometry.json` v3.0 原厂 A/B/D/E/F/G/H 避让坐标（0px 重叠）。
 */
class ClusterPanoramicGeometryTest {

    private data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        fun overlaps(other: Box): Boolean =
            l < other.r && r > other.l && t < other.b && b > other.t
    }

    @Test
    fun fourDifferentiatedPanoramicThemesRegisteredAndResolvable() {
        val panoramic = ClusterTheme.values().filter { it.isPanoramicHud }
        assertEquals(4, panoramic.size)
        assertEquals(
            listOf(
                ClusterTheme.SCIFI_CYBER,
                ClusterTheme.PURE_MINIMAL,
                ClusterTheme.ANIME_POP,
                ClusterTheme.TRACK_WTCR,
            ),
            panoramic,
        )
        for (theme in ClusterTheme.values()) {
            assertEquals(theme, ClusterTheme.fromName(theme.name))
        }
        assertEquals(ClusterTheme.SCIFI_CYBER, ClusterTheme.fromName("UNKNOWN_LEGACY"))
    }

    @Test
    fun panoramicZonesStrictlyAvoidOemZonesABDEFGH() {
        // dim-geometry.json v3.0 OEM 避让区（Zone C 开放给地图，不列入禁区）
        val zoneA = Box(402f, 2f, 1520f, 108f)
        val zoneB = Box(675f, 104f, 1340f, 159f)
        val zoneD = Box(299f, 181f, 365f, 298f)
        val zoneE = Box(243f, 324f, 422f, 429f)
        val zoneF = Box(169f, 443f, 494f, 580f)
        val zoneG = Box(1730f, 247f, 1822f, 578f)
        val zoneH = Box(0f, 620f, 1920f, 720f)
        val oemProtected = listOf(
            "A" to zoneA,
            "B" to zoneB,
            "D" to zoneD,
            "E" to zoneE,
            "F" to zoneF,
            "G" to zoneG,
            "H" to zoneH,
        )

        val ourBoxes = listOf(
            "SHOULDER_LEFT" to Box(
                ClusterGeometry820A.SHOULDER_LEFT_L,
                ClusterGeometry820A.SHOULDER_TOP,
                ClusterGeometry820A.SHOULDER_LEFT_R,
                ClusterGeometry820A.SHOULDER_BOTTOM,
            ),
            "SHOULDER_RIGHT" to Box(
                ClusterGeometry820A.SHOULDER_RIGHT_L,
                ClusterGeometry820A.SHOULDER_TOP,
                ClusterGeometry820A.SHOULDER_RIGHT_R,
                ClusterGeometry820A.SHOULDER_BOTTOM,
            ),
            "ZONE_F_STRIP" to Box(
                ClusterGeometry820A.ZONE_F_LEFT,
                ClusterGeometry820A.ZONE_F_STRIP_TOP,
                ClusterGeometry820A.ZONE_F_RIGHT,
                ClusterGeometry820A.ZONE_F_STRIP_BOTTOM,
            ),
            "PANO_RIGHT" to Box(
                ClusterGeometry820A.PANO_RIGHT_LEFT,
                ClusterGeometry820A.PANO_RIGHT_TOP,
                ClusterGeometry820A.PANO_RIGHT_RIGHT,
                ClusterGeometry820A.PANO_RIGHT_BOTTOM,
            ),
            "BOTTOM_DOCK" to Box(
                ClusterGeometry820A.BOTTOM_DOCK_LEFT,
                ClusterGeometry820A.BOTTOM_DOCK_TOP,
                ClusterGeometry820A.BOTTOM_DOCK_RIGHT,
                ClusterGeometry820A.BOTTOM_DOCK_BOTTOM,
            ),
        )

        for ((ourName, ourBox) in ourBoxes) {
            for ((oemName, oemBox) in oemProtected) {
                assertFalse(
                    "$ourName 不应与原厂 Zone $oemName 重叠 ($ourBox vs $oemBox)",
                    ourBox.overlaps(oemBox),
                )
            }
        }
        // 校验全景右侧卡片严格在 Zone G (1730) 左侧、Zone H (620) 上方，且 Zone B 光轨/LED 严守 y > 159
        assertTrue(ClusterGeometry820A.PANO_RIGHT_RIGHT <= 1712f)
        assertTrue(ClusterGeometry820A.BOTTOM_DOCK_BOTTOM <= 612f)
        assertTrue("Zone B 装饰光轨必须在 159 下方", ClusterGeometry820A.ZONE_B_ACCENT_Y > 159f)
    }

    @Test
    fun unknownDoorStatusNeverFalsePositivesAllClosed() {
        val unknown = ClusterTelemetryData(doorsKnown = false)
        assertFalse(unknown.anyDoorOrLidOpen())
        assertEquals("门盖状态 --", unknown.doorSummaryText())

        val allClosed = ClusterTelemetryData(doorsKnown = true)
        assertFalse(allClosed.anyDoorOrLidOpen())
        assertEquals("四门 / 机盖 / 尾门 · 全闭", allClosed.doorSummaryText())

        val driverOpen = ClusterTelemetryData(doorsKnown = true, doorFlOpen = true)
        assertTrue(driverOpen.anyDoorOrLidOpen())
        assertTrue(driverOpen.doorSummaryText().contains("主驾门"))
    }
}
