package com.cardesk.launcher.oem.drawer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Oem820aOptimizerTest {

    @Test
    fun highRiskAndCorePackagesAreBlocked() {
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("com.quicinc.cne.CNEService", "ecarx.launcher3"))
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("com.qualcomm.qti.dynamicddsservice", "ecarx.launcher3"))
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("com.qualcomm.qti.auth.fidocryptoservice", "ecarx.launcher3"))
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("com.ecarx.parking", "ecarx.launcher3"))
        assertTrue(OemDrawerCatalog.isProtectedFromDisable("com.ecarx.parking", "ecarx.launcher3"))
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("ecarx.launcher3", "ecarx.launcher3"))
        assertFalse(Oem820aOptimizer.isAllowedToOptimize("com.android.systemui", "ecarx.launcher3"))
        assertTrue(Oem820aOptimizer.isAllowedToOptimize("com.qihoo360.vehiclesafe", "ecarx.launcher3"))
        assertTrue(Oem820aOptimizer.PACKAGE_SPECS.none { it.pkg == "com.ecarx.parking" })
        assertEquals(
            Oem820aOptimizer.OptTier.OPTIONAL,
            Oem820aOptimizer.PACKAGE_SPECS.first { it.pkg == "com.ecarx.smartcloud" }.tier,
        )
    }

    @Test
    fun defaultSelectionIncludesOnlySafeEnabledPackages() {
        val statuses = listOf(
            Oem820aOptimizer.OptPackageStatus(
                Oem820aOptimizer.PACKAGE_SPECS.first { it.pkg == "com.qihoo360.vehiclesafe" },
                installed = true,
                enabled = true,
            ),
            Oem820aOptimizer.OptPackageStatus(
                Oem820aOptimizer.PACKAGE_SPECS.first { it.pkg == "com.ecarx.appstore" },
                installed = true,
                enabled = false,
            ),
            Oem820aOptimizer.OptPackageStatus(
                Oem820aOptimizer.PACKAGE_SPECS.first { it.pkg == "com.huawei.dmsdpdevice" },
                installed = true,
                enabled = true,
            ),
        )
        val defaults = Oem820aOptimizer.defaultSelectedPackages(statuses)
        assertEquals(setOf("com.qihoo360.vehiclesafe"), defaults)
    }

    @Test
    fun upgradeDiagJunkRuleMatchesOnlyDiagResidue() {
        assertTrue(Oem820aOptimizer.isUpgradeDiagJunk("diag-work-123"))
        assertTrue(Oem820aOptimizer.isUpgradeDiagJunk("diag-bundle-2026.zip"))
        assertTrue(Oem820aOptimizer.isUpgradeDiagJunk("logcat.full.tmp"))
        assertTrue(Oem820aOptimizer.isUpgradeDiagJunk("crash.hdr"))
        assertFalse(Oem820aOptimizer.isUpgradeDiagJunk("amapauto9"))
        assertFalse(Oem820aOptimizer.isUpgradeDiagJunk("launcher3_config.json"))
    }
}
