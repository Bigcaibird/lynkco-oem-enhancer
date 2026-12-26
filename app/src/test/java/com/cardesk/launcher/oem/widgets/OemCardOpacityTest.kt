package com.cardesk.launcher.oem.widgets

import com.cardesk.launcher.core.CardStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class OemCardOpacityTest {

    @Test
    fun fullOpacityReturnsBaseSingleton() {
        assertSame(OemGlassPalette.DAY, OemGlassPalette.of(night = false, opacityPct = CardStyle.MAX_OPACITY))
        assertSame(OemGlassPalette.NIGHT, OemGlassPalette.of(night = true, opacityPct = 150))
    }

    @Test
    fun zeroOpacityClearsCardAndSoftFillButPreservesBorderAndText() {
        val dayZero = OemGlassPalette.of(night = false, opacityPct = 0)
        assertEquals(0, dayZero.cardBg ushr 24)
        assertEquals(0, dayZero.softBg ushr 24)
        assertEquals(OemGlassPalette.DAY.cardBg and 0x00FFFFFF, dayZero.cardBg and 0x00FFFFFF)
        assertEquals(OemGlassPalette.DAY.softBg and 0x00FFFFFF, dayZero.softBg and 0x00FFFFFF)
        assertEquals(OemGlassPalette.DAY.border, dayZero.border)
        assertEquals(OemGlassPalette.DAY.textMain, dayZero.textMain)
        assertEquals(OemGlassPalette.DAY.accent, dayZero.accent)

        val nightZero = OemGlassPalette.of(night = true, opacityPct = -20)
        assertEquals(0, nightZero.cardBg ushr 24)
        assertEquals(0, nightZero.softBg ushr 24)
        assertEquals(OemGlassPalette.NIGHT.border, nightZero.border)
    }

    @Test
    fun halfOpacityScalesAlphaProportionally() {
        val dayHalf = OemGlassPalette.of(night = false, opacityPct = 50)
        val expectedCardAlpha = ((OemGlassPalette.DAY.cardBg ushr 24) * 0.5f).toInt()
        val actualCardAlpha = dayHalf.cardBg ushr 24
        // 允许四舍五入 ±1
        assert(kotlin.math.abs(actualCardAlpha - expectedCardAlpha) <= 1) {
            "expected ~$expectedCardAlpha, got $actualCardAlpha"
        }
        val expectedSoftAlpha = ((OemGlassPalette.DAY.softBg ushr 24) * 0.5f).toInt()
        val actualSoftAlpha = dayHalf.softBg ushr 24
        assert(kotlin.math.abs(actualSoftAlpha - expectedSoftAlpha) <= 1) {
            "expected ~$expectedSoftAlpha, got $actualSoftAlpha"
        }
    }

    @Test
    fun nativeWidgetAlphaMapsWithVisibilityFloor() {
        assertEquals(1.0f, OemGlassPalette.nativeWidgetAlpha(100), 0.001f)
        assertEquals(1.0f, OemGlassPalette.nativeWidgetAlpha(120), 0.001f)
        assertEquals(0.60f, OemGlassPalette.nativeWidgetAlpha(50), 0.001f)
        assertEquals(0.20f, OemGlassPalette.nativeWidgetAlpha(0), 0.001f)
        assertEquals(0.20f, OemGlassPalette.nativeWidgetAlpha(-10), 0.001f)
    }
}
