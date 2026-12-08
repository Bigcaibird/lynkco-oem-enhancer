package com.cardesk.launcher.oem.widgets

import android.appwidget.AppWidgetProvider
import android.content.ComponentName

/**
 * 原车「+ 添加卡片」卡片库中的 6 张独立 1×2 增强卡片定义。
 *
 * 每一张卡片都作为标准 [AppWidgetProvider] 注册进 `ecarx.launcher3` 的 `AndroidManifest.xml`，
 * 尺寸与原车 1×2 卡片一致（`minWidth=180dp, minHeight=240dp, widgetCategory=home_screen`），
 * 从而完整融入原车编辑模式（卡片库预览、自由添加、长按拖动换位、点 `-` 删除、SQLite 持久化）。
 * 真正的实时交互视图由 [com.cardesk.launcher.oem.OemCardEnhancer.onBindAppWidget] 挂载。
 */
enum class OemWidgetKind(
    val providerClassName: String,
    val viewTag: String,
    val label: String,
) {
    QUICK_CONTROL(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemQuickControlWidgetProvider",
        viewTag = "cardesk_oem_widget_quick_control",
        label = "快捷车控",
    ),
    MUSIC_LYRIC(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemMusicLyricWidgetProvider",
        viewTag = "cardesk_oem_widget_music_lyric",
        label = "音乐歌词",
    ),
    VEHICLE_STATUS(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemVehicleStatusWidgetProvider",
        viewTag = "cardesk_oem_widget_vehicle_status",
        label = "车况续航",
    ),
    CLIMATE(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemClimateWidgetProvider",
        viewTag = "cardesk_oem_widget_climate",
        label = "空调控制",
    ),
    QUICK_APPS(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemQuickAppsWidgetProvider",
        viewTag = "cardesk_oem_widget_quick_apps",
        label = "快捷应用",
    ),
    CLOCK_WEATHER(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemClockWeatherWidgetProvider",
        viewTag = "cardesk_oem_widget_clock_weather",
        label = "时钟天气",
    ),
    TRIP_ENERGY(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemTripEnergyWidgetProvider",
        viewTag = "cardesk_oem_widget_trip_energy",
        label = "行程能耗",
    ),
    AMAP_PIP(
        providerClassName = "com.cardesk.launcher.oem.widgets.OemAmapPipWidgetProvider",
        viewTag = "cardesk_oem_widget_amap_pip",
        label = "高德画中画",
    ),
    ;

    companion object {
        fun fromComponent(component: ComponentName?): OemWidgetKind? {
            val cls = component?.className ?: return null
            return values().firstOrNull { it.providerClassName == cls }
        }
    }
}

abstract class BaseOemCardWidgetProvider : AppWidgetProvider()

class OemQuickControlWidgetProvider : BaseOemCardWidgetProvider()
class OemMusicLyricWidgetProvider : BaseOemCardWidgetProvider()
class OemVehicleStatusWidgetProvider : BaseOemCardWidgetProvider()
class OemClimateWidgetProvider : BaseOemCardWidgetProvider()
class OemQuickAppsWidgetProvider : BaseOemCardWidgetProvider()
class OemClockWeatherWidgetProvider : BaseOemCardWidgetProvider()
class OemTripEnergyWidgetProvider : BaseOemCardWidgetProvider()
class OemAmapPipWidgetProvider : BaseOemCardWidgetProvider()
