package com.cardesk.launcher.cluster

/**
 * 820A 仪表副屏视觉主题（移植自 lynkco-carlink，9 套 1920×720 硬件加速主题）。
 * 仅在车机高德向物理仪表投屏时叠加渲染（中央透明镂空透出高德实时地图）。
 */
enum class ClusterTheme(val label: String, val accentColor: Int) {
    FIGHTER_HUD("战斗机 HUD", 0xFF4ADE80.toInt()),
    NORDIC_ZEN("北欧极简", 0xFF38BDF8.toInt()),
    CYBER_MECHA("赛博霓虹", 0xFF00F0FF.toInt()),
    GT_TWIN_DIAL("经典 GT 双表", 0xFFDAB45C.toInt()),
    WTCR_RACING("领克赛道 WTCR", 0xFFFF661A.toInt()),
    SYNTHWAVE_VINYL("复古合成波", 0xFFF43FB4.toInt()),
    EVA_MECHA("机甲战术舱", 0xFFF59E0B.toInt()),
    ORIENTAL_INK("青绿夜山水", 0xFF2DD4BF.toInt()),
    LIQUID_NEBULA("流体星云玻璃", 0xFFA855F7.toInt());

    companion object {
        fun fromName(name: String?): ClusterTheme =
            values().firstOrNull { it.name == name } ?: FIGHTER_HUD
    }
}

/**
 * 供给 [ClusterThemeOverlayView] 的实时车况与媒体遥测快照（全部来自增强桌面真实数据源）。
 */
data class ClusterTelemetryData(
    val speedKmh: Float = 0f,
    val doorFlOpen: Boolean = false,
    val doorFrOpen: Boolean = false,
    val doorRlOpen: Boolean = false,
    val doorRrOpen: Boolean = false,
    val hoodOpen: Boolean = false,
    val trunkOpen: Boolean = false,
    val tireFlBar: Float? = null,
    val tireFrBar: Float? = null,
    val tireRlBar: Float? = null,
    val tireRrBar: Float? = null,
    val driverTempC: Float? = null,
    val passengerTempC: Float? = null,
    val mediaTitle: String = "",
    val mediaArtist: String = "",
    val mediaLyric: String = "",
    val mediaPlaying: Boolean = false,
) {
    fun anyDoorOrLidOpen(): Boolean =
        doorFlOpen || doorFrOpen || doorRlOpen || doorRrOpen || hoodOpen || trunkOpen

    fun doorSummaryText(): String {
        val open = ArrayList<String>(4)
        if (doorFlOpen) open.add("主驾门")
        if (doorFrOpen) open.add("副驾门")
        if (doorRlOpen) open.add("左后门")
        if (doorRrOpen) open.add("右后门")
        if (hoodOpen) open.add("机盖")
        if (trunkOpen) open.add("尾门")
        return if (open.isEmpty()) "四门 / 机盖 / 尾门 · 全闭" else "未关：${open.joinToString(" ")}"
    }
}

/** 导航快照占位结构（增强桌面运行在地图镂空模式 isTbtMode=false，保留此结构以保持主题视图完整兼容）。 */
data class ClusterNaviSnapshot(
    val navigating: Boolean = false,
    val directionIcon: ByteArray? = null,
    val distance: String = "",
    val distanceUnit: String = "",
    val operation: String = "",
    val where: String = "",
    val title1: String = "",
    val title2: String = "",
)
