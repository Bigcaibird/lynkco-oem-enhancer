package com.cardesk.launcher.core.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * Sonora 车机音乐（`com.sonora.car`）的**协议事实与调用辅助**。
 *
 * ## 协议事实（基于 Sonora `com.sonora.car` 源码）
 *
 * 1. **标准 AndroidX Media3 `MediaSessionService`**（`com.sonora.car.player.SonoraPlaybackService`）：
 *    - 清单同时声明 `androidx.media3.session.MediaSessionService` 与
 *      `android.media.browse.MediaBrowserService`；
 *    - 通过 `ForwardingPlayer` 始终声明并处理 `PLAY` / `PAUSE` / `SEEK_TO` /
 *      `SKIP_TO_NEXT` / `SKIP_TO_PREVIOUS`，可直接走标准 `transportControls` 通道；
 *    - 空队列收到 `play()` 时自动恢复上次队列/推荐歌单起播。
 * 2. **语音直达与后台点播协议**：
 *    - `SonoraPlaybackService` 处理 `ACTION_VOICE_PLAY`：
 *      - `EXTRA_FAVORITE = true` → 拉取并播放「我喜欢」收藏歌单（未登录时回落最近播放/每日推荐）；
 *      - `EXTRA_QUERY` 非空 → 聚合搜索网易云 & QQ 并自动跳过不可播曲目直接起播；
 *      - 参数均空 → 恢复上次队列或推荐起播；
 *    - `MainActivity`（`launchMode=singleTask`）在 `onCreate` 与 `onNewIntent` 读取
 *      `EXTRA_SEARCH_KEYWORD`，直达搜索页并自动执行搜索。
 * 3. **标准 MediaMetadata & 原车桥接**：
 *    - `Title` / `Artist` / `AlbumTitle` 均为标准字段，封面通过 `setArtworkUri` 暴露；
 *    - 不自带 `ecarx.xsf.mediacenter` 客户端，已加入 [MediaBridgePolicy.ELIGIBLE_PACKAGES]，
 *      由桌面媒体桥统一向原车 MediaCenter 转报曲目、封面、进度并承接方向盘方控。
 */
object SonoraMediaSource {

    /** Sonora 车机包名（与 [MediaSources] 的 `sonora` 来源一致）。 */
    const val PACKAGE = "com.sonora.car"

    /** Sonora 展示名称。 */
    const val DISPLAY_NAME = "Sonora"

    /** 品牌主色（与 Sonora `brand_coral` `#FF4D5A` 对齐）。 */
    const val BRAND_COLOR = 0xFFFF4D5A.toInt()

    /** 主界面 Activity（支持 `EXTRA_SEARCH_KEYWORD` 直达搜索）。 */
    const val MAIN_ACTIVITY = "com.sonora.car.ui.MainActivity"

    /** `MediaSessionService` / `MediaBrowserService` 完整类名。 */
    const val PLAYBACK_SERVICE = "com.sonora.car.player.SonoraPlaybackService"

    /** 主界面搜索关键词 Extra（`onCreate` / `onNewIntent` 均处理）。 */
    const val EXTRA_SEARCH_KEYWORD = "com.sonora.car.extra.SEARCH_KEYWORD"

    /** 后台语音播放 Service Action（支持冷/热态唤起、搜歌点播与播放收藏）。 */
    const val ACTION_VOICE_PLAY = "com.sonora.car.action.VOICE_PLAY"

    /** 语音点播关键词 Extra。 */
    const val EXTRA_QUERY = "com.sonora.car.extra.QUERY"

    /** 语音播放收藏歌单标记 Extra。 */
    const val EXTRA_FAVORITE = "com.sonora.car.extra.FAVORITE"

    fun isPackage(pkg: String?): Boolean = pkg?.trim() == PACKAGE

    /** 是否使用标准 `MediaController.TransportControls` 播控通道。 */
    fun usesStandardTransport(): Boolean = true

    /** 是否把 `METADATA_KEY_TITLE` 当成当前歌词行（否：永远为歌名）。 */
    fun titleHoldsLyricLine(): Boolean = false

    /** 打开 Sonora 并直达搜索页执行关键词搜索。 */
    fun openSearch(context: Context, keyword: String): Boolean {
        val kw = keyword.trim()
        if (kw.isEmpty()) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(PACKAGE, MAIN_ACTIVITY))
                .putExtra(EXTRA_SEARCH_KEYWORD, kw)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            context.startActivity(intent)
            Logx.i(LogTags.MEDIA, "Sonora：已拉起搜索页", "kw" to kw)
            true
        }.getOrElse {
            Logx.w(LogTags.MEDIA, "Sonora：拉起搜索页失败", it, "kw" to kw)
            false
        }
    }

    /**
     * 通过 `SonoraPlaybackService` 后台执行语音播放（不抢前台）：
     * - `favorite = true` → 播放收藏音乐；
     * - `query` 非空 → 聚合搜索并直接起播；
     * - 均为空 → 恢复上次队列或推荐歌单起播。
     */
    fun voicePlay(context: Context, query: String = "", favorite: Boolean = false): Boolean {
        val kw = query.trim()
        val intent = Intent(ACTION_VOICE_PLAY)
            .setComponent(ComponentName(PACKAGE, PLAYBACK_SERVICE))
            .putExtra(EXTRA_FAVORITE, favorite)
            .apply {
                if (kw.isNotEmpty()) putExtra(EXTRA_QUERY, kw)
            }
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            Logx.i(LogTags.MEDIA, "Sonora：已下发后台语音播放", "favorite" to favorite, "query" to kw)
            true
        }.getOrElse { err ->
            Logx.w(LogTags.MEDIA, "Sonora：后台语音播放失败", err, "favorite" to favorite, "query" to kw)
            false
        }
    }
}
