package com.cardesk.launcher.vehicle

import com.cardesk.launcher.core.CarPlatform
import com.cardesk.launcher.core.Platforms
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 车控冷启动延迟/未就绪场景回归测试：
 * 1. `Platforms.gatewayPriority` 不再自动包含模拟通道；
 * 2. `VehicleController.retryDelayMs` 满足前台/后台阶梯退避（3s→5s→10s→15s→30s/60s）；
 * 3. `DisconnectedVehicleGateway` 零开销占位（不连接、拒绝写入、返回空读值）；
 * 4. `VehicleInfo` 默认值不暴露模拟假数据，且 `sameContentAs` 正确处理 `Float.NaN`；
 * 5. 自动探测/真车模式下首连失败绝不落入 `MockVehicleGateway`，按阶梯间隔后台重试并在车机服务就绪后自动恢复；
 * 6. 显式模拟模式（`wantReal=false`）直连模拟通道且不排期后台重试；
 * 7. 场景 A：`connect()` 返回 true 但 `isServiceConnected()==false` 时继续排期退避重试、采样不撞击 Binder；
 * 8. 场景 B：断开后重试失败进入占位态会正确 `disconnect()` 旧网关；若旧网关在重试前已自行恢复则不被过期重试覆盖。
 */
class VehicleControllerRetryTest {

    @Before
    fun setUp() {
        VehicleController.resetAfterTest()
    }

    @After
    fun tearDown() {
        VehicleController.resetAfterTest()
    }

    @Test
    fun gatewayPriorityNeverIncludesMockChannel() {
        for (platform in CarPlatform.values()) {
            val priority = Platforms.gatewayPriority(platform)
            assertFalse(
                "平台 ${platform.name} 的自动探测优先级不应包含 mock 通道",
                priority.contains(VehicleGateway.CHANNEL_MOCK),
            )
            assertTrue(
                "平台 ${platform.name} 应优先探测 AdaptAPI",
                priority.firstOrNull() == VehicleGateway.CHANNEL_ADAPTAPI,
            )
        }
    }

    @Test
    fun retryDelayFollowsSteppedBackoffForForegroundAndBackground() {
        assertEquals(3_000L, VehicleController.retryDelayMs(1, onScreen = true))
        assertEquals(5_000L, VehicleController.retryDelayMs(2, onScreen = true))
        assertEquals(10_000L, VehicleController.retryDelayMs(3, onScreen = true))
        assertEquals(15_000L, VehicleController.retryDelayMs(4, onScreen = true))
        assertEquals(30_000L, VehicleController.retryDelayMs(5, onScreen = true))
        assertEquals(30_000L, VehicleController.retryDelayMs(20, onScreen = true))

        // 桌面不在前台时，稳态间隔自动拉长到 60s 降低后台唤醒频率
        assertEquals(60_000L, VehicleController.retryDelayMs(5, onScreen = false))
        assertEquals(60_000L, VehicleController.retryDelayMs(99, onScreen = false))
    }

    @Test
    fun disconnectedGatewayRejectsWritesAndReturnsEmptyState() {
        val gw = DisconnectedVehicleGateway("服务未启动")
        assertEquals(VehicleGateway.CHANNEL_DISCONNECTED, gw.id)
        assertFalse(gw.isConnected())
        assertFalse(gw.isServiceConnected())
        assertFalse(gw.setHvac(HvacIds.AC, HvacIds.ZONE_GLOBAL, 1))
        assertFalse(gw.setTemp(HvacIds.ZONE_DRIVER, 22f))
        assertTrue(gw.readAll().isEmpty())
        assertEquals("服务未启动", gw.lastError())

        gw.updateReason("Car.create() 返回 null")
        assertEquals("Car.create() 返回 null", gw.lastError())
    }

    @Test
    fun defaultVehicleInfoHasNoMockPlaceholderNumbersAndNanContentEquals() {
        val info1 = VehicleInfo()
        val info2 = VehicleInfo()
        assertEquals(-1, info1.rangeKm)
        assertTrue(info1.ambientTemp.isNaN())
        assertEquals("", info1.gear)
        assertEquals("未连接", info1.source)
        assertTrue(info1.tires.all { it.isNaN() })
        assertTrue("两个含 NaN 的未连接快照应判为内容等价，避免每 2s 重绘", info1.sameContentAs(info2))
    }

    @Test
    fun realModeDoesNotFallbackToMockAndRecoversOnBackgroundRetry() {
        var carReady = false
        var factoryCalls = 0
        var onScreen = true
        val scheduledDelays = mutableListOf<Long>()
        val scheduledTasks = ArrayDeque<Runnable>()

        VehicleController.isOnScreenProvider = { onScreen }
        VehicleController.retryScheduler = { delayMs, task ->
            scheduledDelays.add(delayMs)
            scheduledTasks.addLast(task)
        }

        // 第 1 次初始化：真车通道尚未就绪
        VehicleController.startConnectionForTest(wantReal = true, candidateFactory = {
            factoryCalls++
            listOf(FakeRealGateway(succeed = carReady, serviceReady = carReady))
        })
        assertEquals(1, factoryCalls)
        assertFalse("真车失败时绝不能回退模拟车", VehicleController.isMockFallback)
        assertEquals(VehicleGateway.CHANNEL_DISCONNECTED, VehicleController.gateway.id)
        assertFalse(VehicleController.gateway.isConnected())
        assertTrue(VehicleController.isBackgroundRetryScheduled)
        assertEquals(listOf(3_000L), scheduledDelays)

        // 未连接期间采样返回空态，不返回模拟数据
        val pendingInfo = currentVehicleInfo()
        assertEquals(-1, pendingInfo.rangeKm)
        assertTrue(pendingInfo.ambientTemp.isNaN())

        // 第 1~4 次后台重试均未就绪 → 退避 5s → 10s → 15s → 后台 60s
        scheduledTasks.removeFirst().run()
        scheduledTasks.removeFirst().run()
        scheduledTasks.removeFirst().run()
        onScreen = false
        scheduledTasks.removeFirst().run()
        assertEquals(5, factoryCalls)
        assertFalse(VehicleController.isMockFallback)
        assertEquals(VehicleGateway.CHANNEL_DISCONNECTED, VehicleController.gateway.id)
        assertEquals(listOf(3_000L, 5_000L, 10_000L, 15_000L, 60_000L), scheduledDelays)

        // 车机终于启动完成 → 下一次后台重试自动热切换到真车通道并停止重试
        carReady = true
        scheduledTasks.removeFirst().run()
        assertEquals(6, factoryCalls)
        assertFalse(VehicleController.isMockFallback)
        assertEquals("fake-real", VehicleController.gateway.id)
        assertTrue(VehicleController.gateway.isConnected())
        assertTrue(VehicleController.gateway.isServiceConnected())
        assertFalse(VehicleController.isBackgroundRetryScheduled)
        assertEquals(0, VehicleController.retryAttempts)
        assertEquals("Fake Real Car", VehicleController.sourceLabel)
    }

    @Test
    fun emptyRealCandidatesAlsoEntersRetryWithoutMockFallback() {
        val scheduledDelays = mutableListOf<Long>()
        VehicleController.isOnScreenProvider = { true }
        VehicleController.retryScheduler = { delayMs, _ -> scheduledDelays.add(delayMs) }

        VehicleController.startConnectionForTest(wantReal = true, candidateFactory = { emptyList() })
        assertFalse(VehicleController.isMockFallback)
        assertEquals(VehicleGateway.CHANNEL_DISCONNECTED, VehicleController.gateway.id)
        assertTrue(VehicleController.isBackgroundRetryScheduled)
        assertEquals(listOf(3_000L), scheduledDelays)
    }

    @Test
    fun explicitMockModeConnectsWithoutSchedulingRetries() {
        val scheduledDelays = mutableListOf<Long>()
        VehicleController.retryScheduler = { delayMs, _ -> scheduledDelays.add(delayMs) }

        val syncMock = FakeRealGateway(
            succeed = true,
            serviceReady = true,
            customId = VehicleGateway.CHANNEL_MOCK,
            customName = "模拟车辆",
        )
        VehicleController.startConnectionForTest(
            wantReal = false,
            candidateFactory = { emptyList() },
            mockGatewayOverride = syncMock,
        )

        assertEquals(VehicleGateway.CHANNEL_MOCK, VehicleController.gateway.id)
        assertTrue(VehicleController.gateway.isConnected())
        assertFalse(VehicleController.isMockFallback)
        assertFalse("显式模拟模式不应排期后台重试", VehicleController.isBackgroundRetryScheduled)
        assertTrue(scheduledDelays.isEmpty())
    }

    @Test
    fun connectedHandleWithoutServiceReadyKeepsRetryingAndSkipsBinderSampling() {
        val scheduledDelays = mutableListOf<Long>()
        val scheduledTasks = ArrayDeque<Runnable>()
        val gw1 = FakeRealGateway(succeed = true, serviceReady = false)
        var gw2Ready = false

        VehicleController.isOnScreenProvider = { true }
        VehicleController.retryScheduler = { delayMs, task ->
            scheduledDelays.add(delayMs)
            scheduledTasks.addLast(task)
        }

        var round = 0
        VehicleController.startConnectionForTest(wantReal = true, candidateFactory = {
            round++
            if (round == 1) listOf(gw1)
            else listOf(FakeRealGateway(succeed = true, serviceReady = gw2Ready))
        })

        // 句柄已建但底层服务未就绪：继续排期后台重试，状态文案明确提示等待服务，采样零 Binder 早退
        assertTrue(VehicleController.gateway === gw1)
        assertTrue(VehicleController.isBackgroundRetryScheduled)
        assertEquals(listOf(3_000L), scheduledDelays)
        assertTrue(VehicleController.sourceLabel.contains("等待车机服务"))
        val infoWhileWaiting = currentVehicleInfo()
        assertEquals(-1, infoWhileWaiting.rangeKm)
        assertEquals("等待服务期间不应调用 rangeKm Binder", 0, gw1.rangeCalls)

        // 重试时新通道服务已就绪：替换并断开旧句柄，停止重试
        gw2Ready = true
        scheduledTasks.removeFirst().run()
        assertTrue("旧未就绪网关必须被 disconnect()", gw1.disconnected)
        assertTrue(VehicleController.gateway.isServiceConnected())
        assertFalse(VehicleController.isBackgroundRetryScheduled)
        assertEquals(0, VehicleController.retryAttempts)
    }

    @Test
    fun retryFailureDisconnectsOldGatewayAndNeverClobbersSelfRecoveredActiveGateway() {
        val scheduledTasks = ArrayDeque<Runnable>()
        val gw1 = FakeRealGateway(succeed = true, serviceReady = false)
        var nextSucceed = false

        VehicleController.isOnScreenProvider = { true }
        VehicleController.retryScheduler = { _, task -> scheduledTasks.addLast(task) }

        var round = 0
        VehicleController.startConnectionForTest(wantReal = true, candidateFactory = {
            round++
            if (round == 1) listOf(gw1) else listOf(FakeRealGateway(succeed = nextSucceed, serviceReady = nextSucceed))
        })
        assertTrue(VehicleController.gateway === gw1)
        assertEquals(1, scheduledTasks.size)

        // 子场景 1：旧网关在重试触发前自行恢复（onConnected 到达）→ 过期重试任务直接放弃，绝不替换或断开活跃网关
        gw1.serviceReady = true
        scheduledTasks.removeFirst().run()
        assertTrue("已自行恢复的活跃网关绝不能被替换", VehicleController.gateway === gw1)
        assertFalse("已自行恢复的活跃网关绝不能被 disconnect", gw1.disconnected)
        assertEquals(0, VehicleController.retryAttempts)

        // 子场景 2：旧网关未恢复且后续重试失败 → 切入 DisconnectedVehicleGateway 时必须 disconnect 旧网关
        VehicleController.resetAfterTest()
        val gwOld = FakeRealGateway(succeed = true, serviceReady = false)
        val tasks2 = ArrayDeque<Runnable>()
        VehicleController.isOnScreenProvider = { true }
        VehicleController.retryScheduler = { _, task -> tasks2.addLast(task) }
        var r2 = 0
        VehicleController.startConnectionForTest(wantReal = true, candidateFactory = {
            r2++
            if (r2 == 1) listOf(gwOld) else listOf(FakeRealGateway(succeed = false, serviceReady = false))
        })
        tasks2.removeFirst().run()
        assertEquals(VehicleGateway.CHANNEL_DISCONNECTED, VehicleController.gateway.id)
        assertTrue("切入占位通道时必须 disconnect 被替换的旧网关", gwOld.disconnected)
    }

    private class FakeRealGateway(
        private val succeed: Boolean,
        var serviceReady: Boolean,
        private val customId: String = "fake-real",
        private val customName: String = "Fake Real Car",
    ) : VehicleGateway {
        override val id: String = customId
        override val displayName: String = customName
        private var connected = false
        var disconnected = false
        var rangeCalls = 0

        override fun connect(onResult: (Boolean) -> Unit) {
            connected = succeed
            onResult(succeed)
        }

        override fun disconnect() {
            connected = false
            disconnected = true
        }

        override fun isConnected(): Boolean = connected
        override fun isServiceConnected(): Boolean = connected && serviceReady
        override fun setHvac(func: Int, zone: Int, value: Int): Boolean = connected && serviceReady
        override fun setTemp(zone: Int, celsius: Float): Boolean = connected && serviceReady
        override fun readAll(): Map<Int, Int> = emptyMap()
        override fun rangeKm(): Int? {
            rangeCalls++
            return 500
        }
        override fun registerListener(listener: (Int, Int, Int) -> Unit) = Unit
        override fun unregisterListener(listener: (Int, Int, Int) -> Unit) = Unit
        override fun lastError(): String? = if (succeed) null else "Car.create() 返回 null"
    }
}
