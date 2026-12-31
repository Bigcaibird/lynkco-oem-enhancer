package com.cardesk.launcher.cluster

/**
 * 820A 仪表副屏视觉主题（1920×720 硬件加速主题）。
 * 仅在车机高德向物理仪表投屏时叠加渲染（透出高德实时 3D 地图）。
 *
 * 前 4 套为全新全景大地图差异化主题（科幻 / 极简 / 二次元 / 运动），无不透明左右厚幕墙，
 * 严格遵循 `dim-geometry.json` v3.0 A/B/D/E/F/G/H 避让与融合坐标，Zone C 开放给全景地图。
 */
enum class ClusterTheme(val label: String, val accentColor: Int, val isPanoramicHud: Boolean = false) {
    SCIFI_CYBER("科幻·赛博全息", 0xFF00F0FF.toInt(), isPanoramicHud = true),
    PURE_MINIMAL("极简·纯净全景", 0xFFE2E8F0.toInt(), isPanoramicHud = true),
    ANIME_POP("二次元·电音痛车", 0xFFFF5E9C.toInt(), isPanoramicHud = true),
    TRACK_WTCR("运动·WTCR赛道", 0xFFFF5500.toInt(), isPanoramicHud = true),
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
            values().firstOrNull { it.name == name } ?: SCIFI_CYBER
    }
}

/**
 * 供给 [ClusterThemeOverlayView] 的实时车况与媒体遥测快照（全部来自增强桌面真实数据源）。
 */
data class ClusterTelemetryData(
    val speedKmh: Float = 0f,
    /** 车门/机盖/尾门至少有一路真实可读信号（为 false 时绝不误报「四门全闭」）。 */
    val doorsKnown: Boolean = false,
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
    val fuelPercent: Int? = null,
    val avgFuelL100: Double? = null,
    val tripKm: Double? = null,
    val tripMinutes: Int? = null,
    val odometerKm: Int? = null,
    val pm25Indoor: Int? = null,
    val aqiIndoor: Int? = null,
    val batteryVoltage: Float? = null,
    /** 蓄电池电量状态（820A 实车可用：1=正常 / 0=偏低 / null=未知）。 */
    val batteryEnergyLevel: Int? = null,
    val hvacPower: Boolean = false,
    val hvacAuto: Boolean = false,
    val hvacAc: Boolean = false,
    val hvacFanLevel: Int = 0,
    val driverSeatHeat: Int = 0,
    val passengerSeatHeat: Int = 0,
) {
    fun anyDoorOrLidOpen(): Boolean =
        doorsKnown && (doorFlOpen || doorFrOpen || doorRlOpen || doorRrOpen || hoodOpen || trunkOpen)

    fun doorSummaryText(): String {
        if (!doorsKnown) return "门盖状态 --"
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
