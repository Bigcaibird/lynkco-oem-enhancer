package com.cardesk.launcher.vehicle

/**
 * 车控未连接占位通道（零 Binder / 零线程开销）。
 *
 * 当用户选择「自动探测」或「真车通道」但车机服务尚未就绪（例如上车启动较晚、
 * AdaptAPI / CarService 尚未拉起）时，[VehicleController] 绑定此通道而不是回退到
 * [MockVehicleGateway]：
 * - 读写均直接返回未就绪/空值，不造假数据、不产生无效 Binder 撞击；
 * - 由 [VehicleController] 在后台低频退避重试真车通道，就绪后自动热切换为真实通道。
 */
internal class DisconnectedVehicleGateway(
    @Volatile
    private var reason: String = "车机服务尚未就绪，正在后台重试",
) : VehicleGateway {

    override val id: String = VehicleGateway.CHANNEL_DISCONNECTED
    override val displayName: String = "等待车机服务"

    fun updateReason(newReason: String?) {
        if (!newReason.isNullOrBlank()) reason = newReason
    }

    override fun connect(onResult: (Boolean) -> Unit) = onResult(false)

    override fun disconnect() = Unit

    override fun isConnected(): Boolean = false

    override fun isServiceConnected(): Boolean = false

    override fun setHvac(func: Int, zone: Int, value: Int): Boolean = false

    override fun setTemp(zone: Int, celsius: Float): Boolean = false

    override fun readAll(): Map<Int, Int> = emptyMap()

    override fun registerListener(listener: (Int, Int, Int) -> Unit) = Unit

    override fun unregisterListener(listener: (Int, Int, Int) -> Unit) = Unit

    override fun lastError(): String = reason
}
