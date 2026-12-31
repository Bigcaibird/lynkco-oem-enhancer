package com.cardesk.launcher.vehicle

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * E03 实车启动竞态与车控轮询防穿透回归测试：
 * 1. `CarProperties.isCatalogPending()` 在 Path A 首次建连窗口门控，失败/完成后立刻放开（不阻塞 820A/Path-B 设备）；
 * 2. `CarBodySignals.areasOf()` 绝不把兜底数组写入 `areaCache`，且 `invalidate()` 必须清空 `areaCache`；
 * 3. `AdaptapiBody.readDoorZone()` 连续 2 次返回不支持值（255）后写入 `supportCaches`，后续 0 次 Binder 读取；
 * 4. `AdaptapiBody.readWindowsEach()` 连续 2 次读不到后进入 5 分钟退避，后续 0 次浮点通道读取。
 */
class E03VehicleRaceAndPollingTest {

    @Before
    fun setUp() {
        CarProperties.detach()
        AdaptapiBody.clearSupportCache()
    }

    @After
    fun tearDown() {
        CarProperties.detach()
        AdaptapiBody.clearSupportCache()
    }

    @Test
    fun catalogPendingGatesOnlyDuringInitialPathAConnectWindow() {
        // 未连接默认态（单测/冷态）：不阻塞
        assertFalse(CarProperties.isCatalogPending())

        // Path B 同步就绪、Path A 后台线程正在连：必须门控
        CarProperties.setCatalogPendingStateForTest(
            isConnected = true,
            isConnecting = true,
            isPathAFinished = false,
            failCount = 0,
        )
        assertTrue(CarProperties.isCatalogPending())
        assertNull(CarBodySignals.readDoorsViaProperty())
        assertNull(CarBodySignals.readWindowsEach())
        assertNull(CarBodySignals.readHoodTrunkViaProperty())
        assertNull(CarBodySignals.readOdometerKm())
        assertNull(CarBodySignals.readRangeRemainingKm())
        assertNull(CarBodySignals.readOutsideTempC())
        assertNull(McDoorSignals.read())
        assertNull(TripSignals.readTrip1())
        assertNull(TripSignals.readTrip2())

        // Path A 首次尝试失败退出（如 820A / Path-B-only 设备）：立即放开，不永久阻塞
        CarProperties.setCatalogPendingStateForTest(
            isConnected = true,
            isConnecting = false,
            isPathAFinished = true,
            failCount = 1,
        )
        assertFalse(CarProperties.isCatalogPending())

        // 边界回归：Path A 已连上（managerA != null），但固件 getPropertyList() 返回 null 导致 propCatalog == null，
        // 线程完成后（connecting=false, pathAAttemptFinished=true）必须放开，绝不永久饿死全部信号读入口。
        CarProperties.setCatalogPendingStateForTest(
            isConnected = true,
            isConnecting = false,
            isPathAFinished = true,
            failCount = 0,
            hasManagerA = true,
        )
        assertFalse(CarProperties.isCatalogPending())
    }

    @Test
    fun areasOfNeverCachesFallbackIntoAreaCache() {
        val fallback = intArrayOf(0, 1, 2, 3)
        val result = CarBodySignals.areasOf(VehicleIds.DOOR_POS, fallback)
        assertArrayEquals(fallback, result)
        // 兜底数组绝不能写进 areaCache，防止 Path A 尚未加载目录时永久投毒
        assertEquals("空", CarBodySignals.areaCacheSummary())
    }

    @Test
    fun adaptapiDoorZoneUnsupportedMarksUnsupportedAndStopsProbing() {
        var rawCalls = 0
        val gw = FakeGateway(
            serviceConnected = true,
            onReadRaw = { _, _ ->
                rawCalls++
                255 // 固件未实现 BCM_DOOR_POS 恒返回 255
            },
        )

        // 第 1 轮：4 门 + 2 整体，全部返回 255（hit=1）
        AdaptapiBody.readDoors(gw)
        val afterRound1 = rawCalls
        assertTrue("第 1 轮应探测 BCM_DOOR_POS", afterRound1 >= 6)

        // 第 2 轮：再次返回 255（hit=2 -> markUnsupported 写入 supportCaches）
        AdaptapiBody.readDoors(gw)
        val afterRound2 = rawCalls
        assertTrue("第 2 轮应完成二次确认", afterRound2 > afterRound1)

        // 第 3 轮：全部门区与整体均已缓存不支持，BCM_DOOR_POS 零调用
        val callsBeforeRound3 = rawCalls
        AdaptapiBody.readDoors(gw)
        assertEquals("连续 2 次不支持后应彻底停止撞击 BCM_DOOR_POS", callsBeforeRound3, rawCalls)
    }

    @Test
    fun adaptapiWindowPosBacksOffAfterTwoUnreadableRounds() {
        var customizeCalls = 0
        val gw = FakeGateway(
            serviceConnected = true,
            onReadCustomize = { _, _ ->
                customizeCalls++
                null
            },
        )

        // 第 1 轮：4 窗各读一次（hit=1）
        assertNull(AdaptapiBody.readWindowsEach(gw))
        assertEquals(4, customizeCalls)

        // 第 2 轮：4 窗再次读不到（hit=2 -> 写入 5 分钟退避）
        assertNull(AdaptapiBody.readWindowsEach(gw))
        assertEquals(8, customizeCalls)

        // 第 3 轮：退避生效，零浮点 Binder 调用
        assertNull(AdaptapiBody.readWindowsEach(gw))
        assertEquals("连续 2 轮车窗不可读后应进入退避停止撞击 VHAL", 8, customizeCalls)
    }

    private class FakeGateway(
        private val serviceConnected: Boolean,
        private val onReadRaw: (Int, Int) -> Int? = { _, _ -> null },
        private val onReadCustomize: (Int, Int) -> Int? = { _, _ -> null },
    ) : VehicleGateway {
        override val id: String = "fake"
        override val displayName: String = "Fake"
        override fun connect(onResult: (Boolean) -> Unit) = onResult(true)
        override fun disconnect() {}
        override fun isConnected(): Boolean = true
        override fun isServiceConnected(): Boolean = serviceConnected
        override fun setHvac(func: Int, zone: Int, value: Int): Boolean = false
        override fun setTemp(zone: Int, celsius: Float): Boolean = false
        override fun readValue(func: Int, zone: Int): Int? = null
        override fun readAll(): Map<Int, Int> = emptyMap()
        override fun registerListener(listener: (Int, Int, Int) -> Unit) {}
        override fun unregisterListener(listener: (Int, Int, Int) -> Unit) {}
        override fun lastError(): String? = null
        override fun isFunctionSupported(func: Int, zone: Int): Boolean? = null
        override fun readRawFunctionValue(func: Int, zone: Int): Int? = onReadRaw(func, zone)
        override fun readCustomizeFunctionValue(func: Int, zone: Int): Int? = onReadCustomize(func, zone)
    }
}
