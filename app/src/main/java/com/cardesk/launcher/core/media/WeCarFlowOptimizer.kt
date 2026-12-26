package com.cardesk.launcher.core.media

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 原厂爱趣听（`com.tencent.wecarflow`）**安全无损精简器**。
 *
 * ## 为什么只禁用这 11 个组件
 *
 * 经过在 820A 车机复原环境（`emulator-5572`）实测 `dumpsys activity services` 核对：
 *
 * - **严禁触碰（原车耦合）**：
 *   - `FusionService`（`:intraspeechserver`，被原厂媒体中心 `ecarx.xsf.mediacenter` 直接绑定）；
 *   - `com.geely.usb.media.core.*`（原厂 USB 音乐）；
 *   - `LastModeService` / `LastSourceService` / `MediaPlaybackService` / `PlayerService`（音源记忆与播放）。
 * - **绝对安全（纯内部监控/埋点/推送/无入口生态 TTS）**：
 *   - 腾讯 RMonitor 堆分析/FD/Native 内存监控（4 个组件）；
 *   - 神策统计埋点 Provider（1 个组件）；
 *   - 腾讯 TAI 后台 MQTT 推送与场景广播（4 个组件）；
 *   - 腾讯生态离线/在线 TTS（2 个组件，领克车机无入口且无任何外部原车进程调用）。
 *
 * 利用平台签名权限 `CHANGE_COMPONENT_ENABLED_STATE` 在桌面就绪后的后台线程幂等执行，
 * 不阻塞冷启动首帧；未安装爱趣听或非平台签名环境自动静默跳过。
 */
object WeCarFlowOptimizer {

    const val PACKAGE = MediaActions.WECARFLOW_PACKAGE

    /** 已核实无任何原车外部依赖、可安全禁用的组件清单。 */
    val SAFE_DISABLE_COMPONENTS: List<String> = listOf(
        // RMonitor 监控全家桶（含 :rmonitor 进程堆转储）
        "com.tencent.rmonitor.launch.AppLaunchMonitorInstaller",
        "com.tencent.rmonitor.fd.analysis.heap.FdHeapAnalyzeService",
        "com.tencent.rmonitor.fd.analysis.heap.FdHeapAnalyzeJobService",
        "com.tencent.rmonitor.natmem.NatMemReceiver",
        // 神策统计埋点
        "com.sensorsdata.analytics.android.sdk.data.SensorsDataContentProvider",
        // TAI 后台 MQTT 推送与场景消息
        "com.tencent.taes.push.server.PushService",
        "com.tencent.taes.push.TaiPushService",
        "com.tencent.taes.push.PushDispatchService",
        "com.tencent.sceneengine.tai.SceneMsgReceiver",
        // 腾讯生态公共 TTS（领克车机无入口、无外部调用）
        "com.tencent.wecar.tts.server.TtsService",
        "com.tencent.wecar.tts.server.OnlineTtsService",
    )

    private val scheduled = AtomicBoolean(false)

    /** 异步触发一次（每个进程生命周期只跑一次），不阻塞主线程。 */
    fun runAsyncOnce(context: Context) {
        if (!scheduled.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        Thread({
            runCatching { apply(appCtx) }
                .onFailure { Logx.w(LogTags.MEDIA, "爱趣听无损精简执行异常", it) }
        }, "wecarflow-opt").start()
    }

    /**
     * 同步执行幂等精简。
     *
     * @return 本次新禁用的组件数（不含原本已禁用或不存在的组件）
     */
    fun apply(context: Context): Int {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getPackageInfo(PACKAGE, 0)
            true
        }.getOrDefault(false)
        if (!installed) {
            Logx.d(LogTags.MEDIA, "爱趣听无损精简跳过：未安装 $PACKAGE")
            return 0
        }
        if (context.checkSelfPermission("android.permission.CHANGE_COMPONENT_ENABLED_STATE")
            != PackageManager.PERMISSION_GRANTED
        ) {
            Logx.d(LogTags.MEDIA, "爱趣听无损精简跳过：无 CHANGE_COMPONENT_ENABLED_STATE 权限")
            return 0
        }

        var newlyDisabled = 0
        var alreadyDisabled = 0
        var skipped = 0
        for (cls in SAFE_DISABLE_COMPONENTS) {
            val cn = ComponentName(PACKAGE, cls)
            val current = runCatching { pm.getComponentEnabledSetting(cn) }.getOrNull()
            if (current == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                alreadyDisabled++
                continue
            }
            val ok = runCatching {
                pm.setComponentEnabledSetting(
                    cn,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
                true
            }.getOrDefault(false)
            if (ok) newlyDisabled++ else skipped++
        }
        Logx.i(
            LogTags.MEDIA,
            "爱趣听无损精简完成",
            "newlyDisabled" to newlyDisabled,
            "alreadyDisabled" to alreadyDisabled,
            "skipped" to skipped,
            "total" to SAFE_DISABLE_COMPONENTS.size,
        )
        return newlyDisabled
    }
}
