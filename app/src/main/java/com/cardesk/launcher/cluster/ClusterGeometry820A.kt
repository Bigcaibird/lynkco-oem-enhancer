package com.cardesk.launcher.cluster

/**
 * Pixel-exact Lynk&Co 820A 1920x720 cluster occlusion geometry derived from
 * `jimu-dimcast/designer/data/dim-geometry.json` (v3.0).
 *
 * Rules enforced across all 9 unified themes:
 * - Zone A [402..1520, 2..108]  : Opaque OEM top status bar -> strictly avoided
 * - Zone B [675..1340, 104..159]: Translucent OEM RPM bar -> avoided (subtle accent rail safe at y=162)
 * - Zone C [735..1180, 164..273]: OEM TBT prompt -> map stage
 * - Zone D [299..365, 181..298] : OEM speed digits (center 332,240) -> framed by left speed arc, never overwritten
 * - Zone E [243..422, 324..429] : OEM cruise cards (LIM/ACC/LKA) -> strictly inside speed arc clear interior
 * - Zone F [169..494, 443..580] : OEM ADAS lane panel -> speed arc ends at y=434, strictly above y=443
 * - Zone G [1730..1822, 247..578]: OEM right vertical menu -> all right-wing pods end at x <= 1704
 * - Zone H [0..1920, 620..720]  : Opaque OEM bottom status bar -> all foreground elements end at y <= 604
 */
object ClusterGeometry820A {
    const val CANVAS_W = 1920f
    const val CANVAS_H = 720f

    const val ZONE_B_LEFT = 675f
    const val ZONE_B_RIGHT = 1340f
    const val ZONE_B_ACCENT_Y = 162f

    const val SPEED_ARC_CX = 332f
    const val SPEED_ARC_CY = 328f
    const val SPEED_ARC_RADIUS = 188f
    const val SPEED_ARC_START_DEG = 148f
    const val SPEED_ARC_SWEEP_DEG = 244f
    const val MAX_SPEED_KMH = 240f

    const val STAGE_LEFT = 552f
    const val STAGE_TOP = 170f
    const val STAGE_BOTTOM = 604f
    const val STAGE_RIGHT_SPLIT = 1312f
    const val STAGE_RIGHT_PANORAMIC = 1696f

    const val RIGHT_POD_LEFT = 1332f
    const val RIGHT_POD_RIGHT = 1704f

    // 全景大地图主题（科幻 / 极简 / 二次元 / 运动）精确避让与融合坐标（严格遵守 A/B/D/E/F/G/H，Zone C 开放给地图）
    const val ZONE_F_LEFT = 169f
    const val ZONE_F_TOP = 443f
    const val ZONE_F_RIGHT = 494f
    const val ZONE_F_BOTTOM = 580f

    const val ZONE_F_STRIP_TOP = 587f
    const val ZONE_F_STRIP_BOTTOM = 612f

    const val SHOULDER_LEFT_L = 512f
    const val SHOULDER_LEFT_R = 664f
    const val SHOULDER_RIGHT_L = 1356f
    const val SHOULDER_RIGHT_R = 1712f
    const val SHOULDER_TOP = 114f
    const val SHOULDER_BOTTOM = 154f

    const val PANO_RIGHT_LEFT = 1456f
    const val PANO_RIGHT_RIGHT = 1712f
    const val PANO_RIGHT_TOP = 170f
    const val PANO_RIGHT_BOTTOM = 606f

    const val BOTTOM_DOCK_LEFT = 524f
    const val BOTTOM_DOCK_RIGHT = 1704f
    const val BOTTOM_DOCK_TOP = 546f
    const val BOTTOM_DOCK_BOTTOM = 608f
}
