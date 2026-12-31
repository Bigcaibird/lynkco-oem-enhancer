package com.cardesk.launcher.oem.drawer

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.apkstore.ApkEntry
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.oem.OemPluginInstaller
import com.cardesk.launcher.oem.OemTargetProfile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 方案 B（左侧分类侧边栏 + 右侧 5 列大触控磁贴）增强应用抽屉视图。
 *
 * - 视觉风格与设置页家族化统一，支持日间/夜间自适应磨砂玻璃；
 * - 左侧 8 个分类：全部应用 / 最近使用 / 导航出行 / 影音娱乐 / 实用工具 / 系统 / 已隐藏 / 已禁用；
 * - 右侧顶部：搜索框（支持应用名与拼音首字母）+ 字母分段快筛（全部 / A–G / H–N / O–T / U–Z）；
 * - 最近使用横条 + 5 列大磁贴 + 排序模式（◀ / ▶ 快速调序）；
 * - 长按菜单：置顶 / 设为首页画中画 / 应用信息 / 强行停止 / 隐藏 / 禁用·启用 / 卸载。
 */
class OemAppDrawerView(
    context: Context,
    private var night: Boolean,
    private val onClose: () -> Unit,
    private val onAppLaunched: () -> Unit = onClose,
) : FrameLayout(context) {

    private val appCtx = context.applicationContext
    private val prefs = Prefs(appCtx)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cardesk-drawer-loader").apply { isDaemon = true }
    }

    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private var allEntries: List<DrawerAppEntry> = emptyList()
    private var currentVisible: List<DrawerAppEntry> = emptyList()

    private var selectedCategory: DrawerCategory = DrawerCategory.ALL
    private var selectedBucket: LetterBucket = LetterBucket.ALL
    private var searchQuery: String = ""
    private var sortMode: Boolean = false

    private lateinit var panelRoot: LinearLayout
    private lateinit var sidebarCol: LinearLayout
    private lateinit var categoryHost: LinearLayout
    private lateinit var sortToggleBtn: TextView
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: TextView
    private lateinit var bucketRow: LinearLayout
    private lateinit var recentContainer: LinearLayout
    private lateinit var recentChipsRow: LinearLayout
    private lateinit var gridScroll: ScrollView
    private lateinit var gridView: GridLayout
    private lateinit var cloudToolbar: LinearLayout
    private lateinit var cloudStatusText: TextView
    private lateinit var cloudUpdateAllBtn: TextView
    private lateinit var cloudListHost: LinearLayout
    private lateinit var emptyLabel: TextView
    private var activeModal: View? = null

    private var cloudRawEntries: List<ApkEntry> = emptyList()
    private var cloudItems: List<OemDrawerCloudMatcher.CloudAppItem> = emptyList()
    private var cloudLoadedOnce: Boolean = false
    private var cloudLoading: Boolean = false
    private var cloudUpdatedAt: String = ""
    private var cloudError: String? = null
    private var cloudBatchRunning: Boolean = false

    private data class DrawerPalette(
        val panelBg: Int,
        val panelBorder: Int,
        val sidebarBg: Int,
        val divider: Int,
        val tileBg: Int,
        val tileBorder: Int,
        val inputBg: Int,
        val accent: Int,
        val accentSoft: Int,
        val accentText: Int,
        val textMain: Int,
        val textSub: Int,
        val textDim: Int,
        val modalBg: Int,
        val danger: Int,
        val warn: Int,
    )

    private fun palette(): DrawerPalette {
        val alphaPct = prefs.drawerOpacity.coerceIn(35, 100)
        val panelAlpha = (212 * alphaPct / 100).coerceIn(95, 240)
        return if (night) {
            DrawerPalette(
                panelBg = Color.argb(panelAlpha, 12, 20, 30),
                panelBorder = Color.argb(38, 255, 255, 255),
                sidebarBg = Color.argb(26, 255, 255, 255),
                divider = Color.argb(24, 255, 255, 255),
                tileBg = Color.argb(20, 255, 255, 255),
                tileBorder = Color.argb(30, 255, 255, 255),
                inputBg = Color.argb(24, 255, 255, 255),
                accent = 0xFF2DD4BF.toInt(),
                accentSoft = Color.argb(46, 45, 212, 191),
                accentText = 0xFF052026.toInt(),
                textMain = 0xFFF8FAFC.toInt(),
                textSub = 0xFFCBD5E1.toInt(),
                textDim = 0xFF64748B.toInt(),
                modalBg = Color.argb(242, 14, 24, 38),
                danger = 0xFFF87171.toInt(),
                warn = 0xFFFBBF24.toInt(),
            )
        } else {
            DrawerPalette(
                panelBg = Color.argb(panelAlpha, 245, 249, 255),
                panelBorder = Color.argb(36, 15, 23, 42),
                sidebarBg = Color.argb(18, 15, 23, 42),
                divider = Color.argb(20, 15, 23, 42),
                tileBg = Color.argb(185, 255, 255, 255),
                tileBorder = Color.argb(28, 15, 23, 42),
                inputBg = Color.argb(215, 255, 255, 255),
                accent = 0xFF0D9488.toInt(),
                accentSoft = Color.argb(34, 13, 148, 136),
                accentText = 0xFFFFFFFF.toInt(),
                textMain = 0xFF0F172A.toInt(),
                textSub = 0xFF334155.toInt(),
                textDim = 0xFF64748B.toInt(),
                modalBg = Color.argb(248, 250, 252, 255),
                danger = 0xFFDC2626.toInt(),
                warn = 0xFFD97706.toInt(),
            )
        }
    }

    init {
        isClickable = true
        buildUi()
        reloadApps()
    }

    fun updateNightMode(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        removeAllViews()
        activeModal = null
        buildUi()
        renderAll()
    }

    fun reloadApps() {
        io.execute {
            val loaded = queryAllApps()
            mainHandler.post {
                allEntries = loaded
                renderAll()
            }
        }
    }

    fun release() {
        runCatching { io.shutdownNow() }
    }

    // ==================== UI 构建 ====================

    private fun buildUi() {
        val p = palette()
        val padH = px(28)
        val padTop = px(18)
        val padBot = px(18)
        setPadding(padH, padTop, padH, padBot)

        panelRoot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundBg(p.panelBg, p.panelBorder, px(22).toFloat(), px(1))
        }
        addView(panelRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---------- 左侧分类侧边栏 ----------
        sidebarCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.sidebarBg)
            setPadding(px(16), px(20), px(16), px(16))
        }
        panelRoot.addView(sidebarCol, LinearLayout.LayoutParams(px(312), LayoutParams.MATCH_PARENT))

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), 0, px(4), px(16))
        }
        headerRow.addView(
            TextView(context).apply {
                text = "应用抽屉"
                setTextColor(p.textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(28).toFloat())
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        headerRow.addView(
            TextView(context).apply {
                text = "✕"
                gravity = Gravity.CENTER
                setTextColor(p.textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(22).toFloat())
                background = roundBg(p.tileBg, p.tileBorder, px(18).toFloat(), px(1))
                setOnClickListener { onClose() }
            },
            LinearLayout.LayoutParams(px(42), px(42)),
        )
        sidebarCol.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val catScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        categoryHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        catScroll.addView(categoryHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        sidebarCol.addView(catScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部排序开关与提示
        val footerBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(10), 0, 0)
        }
        val sep = View(context).apply { setBackgroundColor(p.divider) }
        footerBox.addView(sep, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(1)).apply { bottomMargin = px(10) })

        val optimizeBtn = TextView(context).apply {
            text = if (OemTargetProfile.targetId == "e03") "⚡ 一键优化" else "⚡ 820A 一键优化"
            gravity = Gravity.CENTER
            setTextColor(p.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(14), px(13), px(14), px(13))
            background = roundBg(p.accentSoft, p.accent, px(14).toFloat(), px(1))
            setOnClickListener { showOneClickOptimizeDialog() }
        }
        footerBox.addView(
            optimizeBtn,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(10) },
        )

        sortToggleBtn = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(14), px(13), px(14), px(13))
            setOnClickListener {
                sortMode = !sortMode
                updateSortToggleVisual()
                renderGrid()
            }
        }
        footerBox.addView(sortToggleBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        footerBox.addView(
            TextView(context).apply {
                text = "长按图标可置顶 / 禁用 / 卸载"
                gravity = Gravity.CENTER
                setTextColor(p.textDim)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(13).toFloat())
                setPadding(0, px(8), 0, 0)
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        sidebarCol.addView(footerBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 竖向分隔线
        panelRoot.addView(View(context).apply { setBackgroundColor(p.divider) }, LinearLayout.LayoutParams(px(1), LayoutParams.MATCH_PARENT))

        // ---------- 右侧主内容区 ----------
        val mainCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), px(18), px(22), px(14))
        }
        panelRoot.addView(mainCol, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // 顶部搜索条 + 字母分段快筛
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(p.inputBg, p.tileBorder, px(18).toFloat(), px(1))
            setPadding(px(14), 0, px(10), 0)
        }
        searchBox.addView(
            TextView(context).apply {
                text = "🔍"
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
                setTextColor(p.textDim)
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(10) },
        )
        searchInput = EditText(context).apply {
            background = null
            hint = "搜索应用名或拼音首字母（如 gddt）"
            setTextColor(p.textMain)
            setHintTextColor(p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(19).toFloat())
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            setText(searchQuery)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString().orEmpty()
                    if (q != searchQuery) {
                        searchQuery = q
                        clearSearchBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                        renderGrid()
                    }
                }
            })
        }
        searchBox.addView(searchInput, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        clearSearchBtn = TextView(context).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
            visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
            setOnClickListener {
                searchInput.setText("")
                hideKeyboard()
            }
        }
        searchBox.addView(clearSearchBtn, LinearLayout.LayoutParams(px(36), px(36)))
        topBar.addView(searchBox, LinearLayout.LayoutParams(px(430), px(52)))
        topBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

        bucketRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(bucketRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        mainCol.addView(topBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })

        // 最近使用横条
        recentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(p.accentSoft, Color.argb(65, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent)), px(14).toFloat(), px(1))
            setPadding(px(14), px(8), px(14), px(8))
        }
        recentContainer.addView(
            TextView(context).apply {
                text = "最近使用"
                setTextColor(p.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(14) },
        )
        val recentHScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        recentChipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentHScroll.addView(recentChipsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        recentContainer.addView(recentHScroll, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        mainCol.addView(recentContainer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })

        // 云端应用顶部操作栏（仅在「云端应用」分类下显示）
        cloudToolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(p.tileBg, p.tileBorder, px(14).toFloat(), px(1))
            setPadding(px(16), px(12), px(16), px(12))
            visibility = View.GONE
        }
        cloudStatusText = TextView(context).apply {
            text = "云端应用库 · Cloudflare R2"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        }
        cloudToolbar.addView(cloudStatusText, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val cloudRefreshBtn = TextView(context).apply {
            text = "🔄 刷新列表"
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(16), px(10), px(16), px(10))
            background = roundBg(p.inputBg, p.tileBorder, px(12).toFloat(), px(1))
            setOnClickListener { fetchCloudApps(force = true) }
        }
        cloudToolbar.addView(
            cloudRefreshBtn,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(12) },
        )
        cloudUpdateAllBtn = TextView(context).apply {
            text = "⬆ 一键更新"
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(20), px(10), px(20), px(10))
            background = roundBg(p.accent, p.accent, px(12).toFloat(), 0)
            setOnClickListener { showBatchCloudUpdateDialog() }
        }
        cloudToolbar.addView(cloudUpdateAllBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        mainCol.addView(cloudToolbar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })

        // 4 列大磁贴网格 + 云端应用列表容器
        gridScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val gridWrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        gridView = GridLayout(context).apply { columnCount = GRID_COLUMNS }
        cloudListHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        emptyLabel = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(18).toFloat())
            setPadding(0, px(80), 0, px(80))
            visibility = View.GONE
        }
        gridWrap.addView(gridView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        gridWrap.addView(cloudListHost, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        gridWrap.addView(emptyLabel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        gridScroll.addView(gridWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        mainCol.addView(gridScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        updateSortToggleVisual()
        renderBuckets()
    }

    private fun updateSortToggleVisual() {
        val p = palette()
        if (sortMode) {
            sortToggleBtn.text = "✓ 完成排序"
            sortToggleBtn.setTextColor(p.accentText)
            sortToggleBtn.background = roundBg(p.accent, p.accent, px(12).toFloat(), px(1))
        } else {
            sortToggleBtn.text = "⇅ 自定义排序"
            sortToggleBtn.setTextColor(p.textMain)
            sortToggleBtn.background = roundBg(p.tileBg, p.tileBorder, px(12).toFloat(), px(1))
        }
    }

    private fun renderAll() {
        renderSidebar()
        renderBuckets()
        renderRecentBar()
        renderGrid()
    }

    private fun renderSidebar() {
        val p = palette()
        val counts = OemDrawerCatalog.categoryCounts(allEntries)
        categoryHost.removeAllViews()
        for (cat in DrawerCategory.values()) {
            val active = cat == selectedCategory
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(14), px(16), px(14))
                background = if (active) {
                    roundBg(p.accentSoft, Color.argb(120, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent)), px(14).toFloat(), px(1))
                } else {
                    null
                }
                setOnClickListener {
                    if (selectedCategory != cat) {
                        selectedCategory = cat
                        if (cat != DrawerCategory.ALL) sortMode = false
                        updateSortToggleVisual()
                        if (cat == DrawerCategory.CLOUD && !cloudLoadedOnce && !cloudLoading) {
                            fetchCloudApps(force = false)
                        }
                        renderAll()
                        gridScroll.scrollTo(0, 0)
                    }
                }
            }
            val color = if (active) p.accent else p.textSub
            row.addView(
                TextView(context).apply {
                    text = cat.icon
                    setTextColor(color)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(22).toFloat())
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(px(32), LayoutParams.WRAP_CONTENT).apply { rightMargin = px(10) },
            )
            row.addView(
                TextView(context).apply {
                    text = cat.label
                    setTextColor(if (active) p.accent else p.textMain)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                },
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                TextView(context).apply {
                    text = if (cat == DrawerCategory.CLOUD) {
                        when {
                            cloudLoading -> "…"
                            cloudLoadedOnce -> cloudItems.size.toString()
                            else -> "☁"
                        }
                    } else {
                        (counts[cat] ?: 0).toString()
                    }
                    setTextColor(if (active) p.accent else p.textDim)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            categoryHost.addView(
                row,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(6) },
            )
        }
    }

    private fun renderBuckets() {
        bucketRow.visibility = if (selectedCategory == DrawerCategory.CLOUD) View.GONE else View.VISIBLE
        if (selectedCategory == DrawerCategory.CLOUD) return
        val p = palette()
        bucketRow.removeAllViews()
        for (bucket in LetterBucket.values()) {
            val active = bucket == selectedBucket
            val chip = TextView(context).apply {
                text = bucket.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) p.accentText else p.textSub)
                background = roundBg(
                    if (active) p.accent else p.tileBg,
                    if (active) p.accent else p.tileBorder,
                    px(13).toFloat(),
                    px(1),
                )
                setPadding(px(16), px(10), px(16), px(10))
                setOnClickListener {
                    if (selectedBucket != bucket) {
                        selectedBucket = bucket
                        renderBuckets()
                        renderGrid()
                    }
                }
            }
            bucketRow.addView(
                chip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = px(8) },
            )
        }
    }

    private fun renderRecentBar() {
        val recents = allEntries
            .filter { it.enabled && !it.hidden && it.recentIndex >= 0 }
            .sortedBy { it.recentIndex }
            .take(6)
        if (recents.isEmpty() || selectedCategory != DrawerCategory.ALL || searchQuery.isNotBlank()) {
            recentContainer.visibility = View.GONE
            return
        }
        recentContainer.visibility = View.VISIBLE
        recentChipsRow.removeAllViews()
        val p = palette()
        for (item in recents) {
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg(p.tileBg, p.tileBorder, px(11).toFloat(), px(1))
                setPadding(px(8), px(5), px(12), px(5))
                setOnClickListener { launchApp(item) }
                setOnLongClickListener {
                    showAppMenu(item)
                    true
                }
            }
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(loadIconCached(item))
            }
            chip.addView(iv, LinearLayout.LayoutParams(px(36), px(36)).apply { rightMargin = px(10) })
            chip.addView(
                TextView(context).apply {
                    text = item.label
                    setTextColor(p.textMain)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            recentChipsRow.addView(
                chip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(10) },
            )
        }
    }

    private fun renderGrid() {
        if (selectedCategory == DrawerCategory.CLOUD) {
            cloudToolbar.visibility = View.VISIBLE
            gridView.visibility = View.GONE
            cloudListHost.visibility = View.VISIBLE
            renderCloudPane()
            return
        }
        cloudToolbar.visibility = View.GONE
        gridView.visibility = View.VISIBLE
        cloudListHost.visibility = View.GONE

        val p = palette()
        val list = OemDrawerCatalog.filterAndSort(
            entries = allEntries,
            category = selectedCategory,
            letterBucket = selectedBucket,
            query = searchQuery,
            pinnedOrder = prefs.drawerPinnedApps,
            customOrder = prefs.appOrder,
        )
        currentVisible = list
        gridView.removeAllViews()

        if (list.isEmpty()) {
            emptyLabel.visibility = View.VISIBLE
            emptyLabel.text = when {
                searchQuery.isNotBlank() -> "未找到匹配「$searchQuery」的应用"
                selectedCategory == DrawerCategory.DISABLED -> "当前没有已禁用的应用"
                selectedCategory == DrawerCategory.HIDDEN -> "当前没有已隐藏的应用"
                selectedCategory == DrawerCategory.RECENT -> "暂无最近使用记录"
                else -> "此分类暂无应用"
            }
            return
        }
        emptyLabel.visibility = View.GONE

        val gap = px(16)
        val tileHeight = px(176)
        list.forEachIndexed { idx, entry ->
            val tile = buildTileView(entry, idx, list.size, p)
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = tileHeight
                columnSpec = GridLayout.spec(idx % GRID_COLUMNS, 1f)
                rowSpec = GridLayout.spec(idx / GRID_COLUMNS)
                setMargins(
                    if (idx % GRID_COLUMNS == 0) 0 else gap / 2,
                    0,
                    if (idx % GRID_COLUMNS == GRID_COLUMNS - 1) 0 else gap / 2,
                    gap,
                )
            }
            gridView.addView(tile, lp)
        }
    }

    private fun buildTileView(entry: DrawerAppEntry, idx: Int, total: Int, p: DrawerPalette): View {
        val tile = FrameLayout(context).apply {
            background = roundBg(p.tileBg, p.tileBorder, px(18).toFloat(), px(1))
            alpha = if (entry.enabled) 1f else 0.72f
            setOnClickListener {
                if (sortMode) return@setOnClickListener
                if (!entry.enabled) {
                    showEnablePrompt(entry)
                } else {
                    launchApp(entry)
                }
            }
            setOnLongClickListener {
                showAppMenu(entry)
                true
            }
        }

        // 右上角徽标（置顶 / 已禁用 / 已隐藏 / 分类）
        val badgeText = when {
            !entry.enabled -> "已禁用"
            entry.hidden -> "已隐藏"
            entry.pinned -> "置顶"
            else -> entry.category.label.take(2)
        }
        val badgeColor = when {
            !entry.enabled -> p.danger
            entry.pinned -> p.accent
            else -> p.textDim
        }
        val badgeBg = when {
            !entry.enabled -> Color.argb(38, Color.red(p.danger), Color.green(p.danger), Color.blue(p.danger))
            entry.pinned -> p.accentSoft
            else -> Color.TRANSPARENT
        }
        val badge = TextView(context).apply {
            text = badgeText
            setTextColor(badgeColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            if (badgeBg != Color.TRANSPARENT) {
                background = roundBg(badgeBg, Color.TRANSPARENT, px(8).toFloat(), 0)
                setPadding(px(8), px(3), px(8), px(3))
            }
        }
        tile.addView(
            badge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = px(12)
                rightMargin = px(12)
            },
        )

        // 中央图标 + 名称
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(12), px(18), px(12), px(12))
        }
        val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(loadIconCached(entry))
        }
        content.addView(iconView, LinearLayout.LayoutParams(px(86), px(86)).apply { bottomMargin = px(12) })
        content.addView(
            TextView(context).apply {
                text = entry.label
                gravity = Gravity.CENTER
                setTextColor(p.textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        tile.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 排序模式：底部左右微调按钮
        if (sortMode && selectedCategory == DrawerCategory.ALL) {
            val controls = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(px(8), px(4), px(8), px(6))
            }
            if (idx > 0) {
                controls.addView(makeMoveBtn("◀", p) { reorderApp(entry, -1) })
            }
            controls.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (idx < total - 1) {
                controls.addView(makeMoveBtn("▶", p) { reorderApp(entry, 1) })
            }
            tile.addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }

        return tile
    }

    private fun makeMoveBtn(label: String, p: DrawerPalette, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            background = roundBg(p.accent, p.accent, px(10).toFloat(), 0)
            layoutParams = LinearLayout.LayoutParams(px(42), px(32))
            setOnClickListener { onClick() }
        }

    // ==================== 长按快捷菜单与动作 ====================

    private fun showAppMenu(entry: DrawerAppEntry) {
        dismissModal()
        val p = palette()
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            isClickable = true
            setOnClickListener { dismissModal() }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(p.modalBg, Color.argb(120, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent)), px(22).toFloat(), px(1))
            setPadding(px(20), px(18), px(20), px(18))
            isClickable = true
        }

        // 标题行
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(12))
        }
        head.addView(
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(loadIconCached(entry))
            },
            LinearLayout.LayoutParams(px(40), px(40)).apply { rightMargin = px(12) },
        )
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(context).apply {
            text = entry.label
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(context).apply {
            text = entry.pkg
            setTextColor(p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(11).toFloat())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        head.addView(titleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        card.addView(head, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(View(context).apply { setBackgroundColor(p.divider) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(1)).apply { bottomMargin = px(8) })

        // 1. 置顶 / 取消置顶
        if (entry.enabled && !entry.hidden) {
            card.addView(menuActionRow(if (entry.pinned) "📌 取消置顶" else "📌 置顶常用", p.accent) {
                togglePin(entry)
                dismissModal()
            })
        }
        // 2. 设为首页画中画应用
        if (entry.enabled) {
            card.addView(menuActionRow("🖼 设为首页画中画应用", p.textMain) {
                setAsHomePipApp(entry)
                dismissModal()
            })
        }
        // 3. 应用信息
        card.addView(menuActionRow("ℹ 应用信息", p.textMain) {
            dismissModal()
            openAppInfo(entry.pkg)
        })
        // 4. 强行停止
        if (entry.enabled && entry.pkg != context.packageName) {
            card.addView(menuActionRow("⏹ 强行停止", p.warn) {
                dismissModal()
                forceStopApp(entry)
            })
        }
        // 5. 隐藏 / 取消隐藏
        if (entry.enabled) {
            card.addView(menuActionRow(if (entry.hidden) "👁 取消隐藏" else "👁 隐藏此应用", p.textSub) {
                toggleHidden(entry)
                dismissModal()
            })
        }
        // 6. 禁用 / 启用（核心保命包禁止禁用）
        val protectedPkg = OemDrawerCatalog.isProtectedFromDisable(entry.pkg, context.packageName)
        if (!entry.enabled) {
            card.addView(menuActionRow("✓ 启用应用", p.accent) {
                dismissModal()
                setAppEnabled(entry, true)
            })
        } else if (!protectedPkg) {
            card.addView(menuActionRow("⊘ 禁用应用", p.danger) {
                dismissModal()
                confirmAction(
                    title = "禁用「${entry.label}」？",
                    message = "禁用后该应用将停止运行并移至左侧「已禁用」分类，随时可重新启用。",
                    confirmLabel = "确认禁用",
                    confirmColor = p.danger,
                ) { setAppEnabled(entry, false) }
            })
        }
        // 7. 卸载（仅非系统应用）
        if (!entry.isSystemApp && entry.pkg != context.packageName) {
            card.addView(menuActionRow("🗑 卸载应用", p.danger) {
                dismissModal()
                confirmAction(
                    title = "卸载「${entry.label}」？",
                    message = "将彻底移除该第三方应用及其本地数据。",
                    confirmLabel = "确认卸载",
                    confirmColor = p.danger,
                ) { uninstallApp(entry) }
            })
        }

        scrim.addView(card, LayoutParams(px(440), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activeModal = scrim
    }

    private fun showEnablePrompt(entry: DrawerAppEntry) {
        val p = palette()
        confirmAction(
            title = "启用「${entry.label}」？",
            message = "该应用当前处于已禁用状态，是否立即恢复启用？",
            confirmLabel = "立即启用",
            confirmColor = p.accent,
        ) { setAppEnabled(entry, true) }
    }

    private fun confirmAction(
        title: String,
        message: String,
        confirmLabel: String,
        confirmColor: Int,
        onConfirm: () -> Unit,
    ) {
        dismissModal()
        val p = palette()
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(160, 0, 0, 0))
            isClickable = true
            setOnClickListener { dismissModal() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(p.modalBg, p.panelBorder, px(22).toFloat(), px(1))
            setPadding(px(24), px(22), px(24), px(20))
            isClickable = true
        }
        card.addView(TextView(context).apply {
            text = title
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(18).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(context).apply {
            text = message
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
            setPadding(0, px(10), 0, px(20))
        })
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        btnRow.addView(
            TextView(context).apply {
                text = "取消"
                gravity = Gravity.CENTER
                setTextColor(p.textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                background = roundBg(p.tileBg, p.tileBorder, px(12).toFloat(), px(1))
                setPadding(px(22), px(10), px(22), px(10))
                setOnClickListener { dismissModal() }
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(12) },
        )
        btnRow.addView(
            TextView(context).apply {
                text = confirmLabel
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                background = roundBg(confirmColor, confirmColor, px(12).toFloat(), 0)
                setPadding(px(22), px(10), px(22), px(10))
                setOnClickListener {
                    dismissModal()
                    onConfirm()
                }
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        card.addView(btnRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scrim.addView(card, LayoutParams(px(400), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activeModal = scrim
    }

    private fun menuActionRow(label: String, textColor: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(18), px(15), px(18), px(15))
            background = roundBg(Color.TRANSPARENT, Color.TRANSPARENT, px(12).toFloat(), 0)
            setOnClickListener { onClick() }
        }

    fun dismissModal(): Boolean {
        val m = activeModal ?: return false
        removeView(m)
        activeModal = null
        return true
    }

    // ==================== 云端应用库 + 一键更新 ====================

    private fun queryLocalAppsForCloudMatch(): List<OemDrawerCloudMatcher.LocalAppInfo> {
        val pm = appCtx.packageManager
        val installed = runCatching { pm.getInstalledPackages(0) }.getOrNull().orEmpty()
        return installed.mapNotNull { pi ->
            val pkg = pi.packageName ?: return@mapNotNull null
            val ai = pi.applicationInfo ?: return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(ai).toString().trim() }.getOrNull().orEmpty().ifEmpty { pkg }
            @Suppress("DEPRECATION")
            val verCode = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
            OemDrawerCloudMatcher.LocalAppInfo(pkg = pkg, label = label, versionCode = verCode)
        }
    }

    private fun recomputeCloudMatches() {
        val locals = queryLocalAppsForCloudMatch()
        cloudItems = OemDrawerCloudMatcher.resolveCloudItems(
            cloudEntries = cloudRawEntries,
            localApps = locals,
            cloudInstalledKeys = prefs.cloudInstalled,
            selfPkg = appCtx.packageName,
        )
    }

    private fun fetchCloudApps(force: Boolean) {
        if (cloudLoading && !force) return
        cloudLoading = true
        cloudError = null
        renderSidebar()
        if (selectedCategory == DrawerCategory.CLOUD) renderCloudPane()
        io.execute {
            val result = ApkStore.fetchIndex(appCtx)
            when (result) {
                is ApkStore.FetchResult.Ok -> {
                    val filtered = OemDrawerCloudMatcher.filterForTarget(result.index.items, OemTargetProfile.targetId)
                    cloudRawEntries = filtered
                    cloudUpdatedAt = result.index.updatedAt.take(10)
                    recomputeCloudMatches()
                    cloudLoadedOnce = true
                    cloudError = null
                }
                is ApkStore.FetchResult.Failed -> {
                    cloudError = result.reason
                }
            }
            cloudLoading = false
            mainHandler.post {
                renderSidebar()
                if (selectedCategory == DrawerCategory.CLOUD) renderCloudPane()
            }
        }
    }

    private fun renderCloudPane() {
        val p = palette()
        val updatable = OemDrawerCloudMatcher.updatableItems(cloudItems)
        cloudStatusText.text = when {
            cloudLoading -> "正在从 Cloudflare R2 拉取云端应用清单…"
            cloudError != null -> "拉取清单失败：${cloudError}（点击右侧刷新重试）"
            !cloudLoadedOnce -> "点击「刷新列表」加载云端应用"
            cloudItems.isEmpty() -> "云端暂无适配当前车型的应用"
            else -> {
                val datePart = if (cloudUpdatedAt.isNotEmpty()) " · 更新于 $cloudUpdatedAt" else ""
                "云端共 ${cloudItems.size} 个应用 · 本地可更新 ${updatable.size} 个$datePart"
            }
        }

        val canBatch = !cloudLoading && !cloudBatchRunning && updatable.isNotEmpty()
        cloudUpdateAllBtn.text = if (updatable.isNotEmpty()) "⬆ 一键更新（${updatable.size}）" else "⬆ 一键更新"
        cloudUpdateAllBtn.isEnabled = canBatch
        cloudUpdateAllBtn.alpha = if (canBatch) 1f else 0.45f

        cloudListHost.removeAllViews()
        val visible = OemDrawerCloudMatcher.filterByQuery(cloudItems, searchQuery)
        if (visible.isEmpty()) {
            emptyLabel.visibility = View.VISIBLE
            emptyLabel.text = when {
                cloudLoading -> "正在加载云端应用列表…"
                cloudError != null -> "无法连接云端应用库（${cloudError}）"
                searchQuery.isNotBlank() -> "未找到匹配「$searchQuery」的云端应用"
                else -> "云端暂无应用"
            }
            return
        }
        emptyLabel.visibility = View.GONE

        for (item in visible) {
            val e = item.entry
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg(
                    if (item.state == OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE) p.accentSoft else p.tileBg,
                    if (item.state == OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE) p.accent else p.tileBorder,
                    px(16).toFloat(),
                    px(1),
                )
                setPadding(px(20), px(16), px(20), px(16))
            }

            // 左侧云图标徽标
            val iconBadge = TextView(context).apply {
                text = when (item.state) {
                    OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE -> "⬆"
                    OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE -> "✓"
                    OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED -> "☁"
                }
                gravity = Gravity.CENTER
                setTextColor(
                    when (item.state) {
                        OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE -> p.accent
                        OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE -> p.textSub
                        OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED -> p.textDim
                    },
                )
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(24).toFloat())
                background = roundBg(p.inputBg, p.tileBorder, px(14).toFloat(), px(1))
            }
            row.addView(iconBadge, LinearLayout.LayoutParams(px(54), px(54)).apply { rightMargin = px(16) })

            // 中间信息列
            val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(context).apply {
                text = e.name
                setTextColor(p.textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(10) })
            titleRow.addView(TextView(context).apply {
                text = item.state.badge
                setTextColor(
                    when (item.state) {
                        OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE -> p.accentText
                        OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE -> p.accent
                        OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED -> p.textDim
                    },
                )
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(13).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                setPadding(px(10), px(3), px(10), px(3))
                background = roundBg(
                    when (item.state) {
                        OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE -> p.accent
                        OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE -> p.accentSoft
                        OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED -> p.inputBg
                    },
                    Color.TRANSPARENT,
                    px(8).toFloat(),
                    0,
                )
            })
            infoCol.addView(titleRow)

            val metaParts = mutableListOf<String>()
            item.matchedLocal?.let { metaParts.add("本地：${it.label}") }
            if (e.size > 0L) metaParts.add(Oem820aOptimizer.formatBytes(e.size))
            if (e.addedAt.isNotBlank()) metaParts.add(e.addedAt.take(10))
            metaParts.add(e.file)
            infoCol.addView(TextView(context).apply {
                text = metaParts.joinToString("  ·  ")
                setTextColor(p.textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, px(4), 0, 0)
            })
            row.addView(infoCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = px(16) })

            // 右侧操作按钮
            val actionLabel = when (item.state) {
                OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE -> "立即更新"
                OemDrawerCloudMatcher.CloudMatchState.UP_TO_DATE -> "重新安装"
                OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED -> "下载安装"
            }
            val isPrimary = item.state == OemDrawerCloudMatcher.CloudMatchState.UPDATE_AVAILABLE ||
                item.state == OemDrawerCloudMatcher.CloudMatchState.NOT_INSTALLED
            val actionBtn = TextView(context).apply {
                text = actionLabel
                gravity = Gravity.CENTER
                setTextColor(if (isPrimary) p.accentText else p.textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                setPadding(px(22), px(12), px(22), px(12))
                background = roundBg(
                    if (isPrimary) p.accent else p.inputBg,
                    if (isPrimary) p.accent else p.tileBorder,
                    px(12).toFloat(),
                    px(1),
                )
                setOnClickListener { showSingleCloudDownloadDialog(e) }
            }
            row.addView(actionBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            cloudListHost.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(12) })
        }
    }

    private fun showSingleCloudDownloadDialog(entry: ApkEntry) {
        dismissModal()
        val p = palette()
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            isClickable = true
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(p.modalBg, p.panelBorder, px(22).toFloat(), px(1))
            setPadding(px(28), px(24), px(28), px(22))
            isClickable = true
        }
        card.addView(TextView(context).apply {
            text = "下载并安装 · ${entry.name}"
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(22).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        })
        val statusTv = TextView(context).apply {
            text = "正在连接云端下载…"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            setPadding(0, px(12), 0, px(16))
        }
        card.addView(statusTv)
        val closeBtn = TextView(context).apply {
            text = "后台运行 / 关闭"
            gravity = Gravity.CENTER
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(20), px(11), px(20), px(11))
            background = roundBg(p.tileBg, p.tileBorder, px(12).toFloat(), px(1))
            setOnClickListener { dismissModal() }
        }
        card.addView(closeBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
        scrim.addView(card, LayoutParams(px(560), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activeModal = scrim

        io.execute {
            val apk = ApkStore.download(
                context = appCtx,
                entry = entry,
                onDetail = { done, total, elapsedMs ->
                    val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                    val bps = if (elapsedMs > 0L) done * 1000.0 / elapsedMs else 0.0
                    val speed = if (bps > 0.0) " · ${TransferFormat.speed(bps)}" else ""
                    mainHandler.post {
                        statusTv.text = "下载中 $pct%（${Oem820aOptimizer.formatBytes(done)} / ${Oem820aOptimizer.formatBytes(total)}$speed）"
                    }
                },
            )
            if (apk == null) {
                mainHandler.post {
                    statusTv.text = "下载或校验失败，请检查网络后重试"
                    statusTv.setTextColor(p.danger)
                    closeBtn.text = "关闭"
                }
                return@execute
            }
            mainHandler.post { statusTv.text = "下载校验通过，正在静默安装…" }
            val res = ApkStore.install(appCtx, apk)
            val ok = res is AppUpdate.InstallResult.Silent || res is AppUpdate.InstallResult.Installer
            if (ok) {
                prefs.markCloudInstalled(entry.sha256, entry.file)
                if (entry.packageName == "com.ecarx.systemui.plugin" ||
                    entry.file.lowercase(java.util.Locale.ROOT).contains("systemui")
                ) {
                    runCatching { OemPluginInstaller.onDockPluginInstalledExternally(appCtx) }
                }
                recomputeCloudMatches()
            }
            mainHandler.post {
                statusTv.text = when (res) {
                    AppUpdate.InstallResult.Silent -> "✓ 安装成功！"
                    is AppUpdate.InstallResult.Installer -> "已拉起系统安装器，请按提示确认"
                    is AppUpdate.InstallResult.Fail -> "安装失败：${res.reason}"
                }
                statusTv.setTextColor(if (ok) p.accent else p.danger)
                closeBtn.text = "完成"
                reloadApps()
                if (selectedCategory == DrawerCategory.CLOUD) renderCloudPane()
            }
        }
    }

    private fun showBatchCloudUpdateDialog() {
        val updatable = OemDrawerCloudMatcher.updatableItems(cloudItems)
        if (updatable.isEmpty()) {
            toast("本地已安装的云端应用均已是最新版本")
            return
        }
        dismissModal()
        val p = palette()
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            isClickable = true
            setOnClickListener { if (!cloudBatchRunning) dismissModal() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(p.modalBg, p.panelBorder, px(22).toFloat(), px(1))
            setPadding(px(26), px(22), px(26), px(20))
            isClickable = true
        }
        card.addView(TextView(context).apply {
            text = "⬆ 一键更新本地已安装的云端应用（${updatable.size} 项）"
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(22).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        })
        val subTv = TextView(context).apply {
            text = "仅更新本机已存在且云端有更新版本的应用，下载后自动校验 SHA-256 并静默安装"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
            setPadding(0, px(6), 0, px(12))
        }
        card.addView(subTv)

        val selected = LinkedHashSet<String>(updatable.map { it.entry.url })
        val progressByUrl = HashMap<String, String>()
        val scroll = ScrollView(context)
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, px(14), 0, 0)
        }
        val closeBtn = TextView(context).apply {
            text = "关闭"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(20), px(11), px(20), px(11))
            background = roundBg(p.tileBg, p.tileBorder, px(12).toFloat(), px(1))
            setOnClickListener { if (!cloudBatchRunning) dismissModal() }
        }
        val startBtn = TextView(context).apply {
            text = "开始一键更新（${selected.size}）"
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(24), px(11), px(24), px(11))
            background = roundBg(p.accent, p.accent, px(12).toFloat(), 0)
        }
        btnRow.addView(closeBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(12) })
        btnRow.addView(startBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(btnRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scrim.addView(card, LayoutParams(px(960), px(640), Gravity.CENTER))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activeModal = scrim

        fun renderBatchRows() {
            listBox.removeAllViews()
            for (item in updatable) {
                val url = item.entry.url
                val checked = url in selected
                val stText = progressByUrl[url] ?: if (checked) "待更新" else "已跳过"
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundBg(
                        if (checked) p.accentSoft else p.tileBg,
                        if (checked) p.accent else p.tileBorder,
                        px(12).toFloat(),
                        px(1),
                    )
                    setPadding(px(16), px(12), px(16), px(12))
                    if (!cloudBatchRunning) {
                        setOnClickListener {
                            if (checked) selected.remove(url) else selected.add(url)
                            renderBatchRows()
                        }
                    }
                }
                row.addView(TextView(context).apply {
                    text = if (checked) "☑" else "☐"
                    setTextColor(if (checked) p.accent else p.textDim)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
                }, LinearLayout.LayoutParams(px(34), LayoutParams.WRAP_CONTENT))

                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(context).apply {
                    text = "${item.entry.name}  （本地：${item.matchedLocal?.label.orEmpty()}）"
                    setTextColor(p.textMain)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                col.addView(TextView(context).apply {
                    text = "${item.entry.file}  ·  ${Oem820aOptimizer.formatBytes(item.entry.size)}"
                    setTextColor(p.textSub)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(13).toFloat())
                })
                row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = px(12) })

                row.addView(TextView(context).apply {
                    text = stText
                    setTextColor(
                        when {
                            stText.startsWith("✓") -> p.accent
                            stText.startsWith("✕") -> p.danger
                            else -> p.textSub
                        },
                    )
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                })
                listBox.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(8) })
            }
            val canStart = !cloudBatchRunning && selected.isNotEmpty()
            startBtn.isEnabled = canStart
            startBtn.alpha = if (canStart) 1f else 0.45f
            startBtn.text = if (cloudBatchRunning) "正在批量更新…" else "开始一键更新（${selected.size}）"
            closeBtn.alpha = if (cloudBatchRunning) 0.45f else 1f
        }
        renderBatchRows()

        startBtn.setOnClickListener {
            if (cloudBatchRunning || selected.isEmpty()) return@setOnClickListener
            val targets = updatable.filter { it.entry.url in selected }
            cloudBatchRunning = true
            renderBatchRows()
            io.execute {
                var okCnt = 0
                var failCnt = 0
                for ((idx, item) in targets.withIndex()) {
                    val e = item.entry
                    mainHandler.post {
                        subTv.text = "正在更新第 ${idx + 1}/${targets.size} 个：${e.name}…"
                        progressByUrl[e.url] = "下载中 0%"
                        renderBatchRows()
                    }
                    val apk = ApkStore.download(
                        context = appCtx,
                        entry = e,
                        onDetail = { done, total, elapsedMs ->
                            val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                            val bps = if (elapsedMs > 0L) done * 1000.0 / elapsedMs else 0.0
                            val spd = if (bps > 0.0) " ${TransferFormat.speed(bps)}" else ""
                            mainHandler.post {
                                progressByUrl[e.url] = "下载 $pct%$spd"
                                renderBatchRows()
                            }
                        },
                    )
                    if (apk == null) {
                        failCnt++
                        mainHandler.post {
                            progressByUrl[e.url] = "✕ 下载失败"
                            renderBatchRows()
                        }
                        continue
                    }
                    mainHandler.post {
                        progressByUrl[e.url] = "安装中…"
                        renderBatchRows()
                    }
                    val res = ApkStore.install(appCtx, apk)
                    val ok = res is AppUpdate.InstallResult.Silent || res is AppUpdate.InstallResult.Installer
                    if (ok) {
                        okCnt++
                        prefs.markCloudInstalled(e.sha256, e.file)
                        mainHandler.post {
                            progressByUrl[e.url] = "✓ 已更新"
                            renderBatchRows()
                        }
                    } else {
                        failCnt++
                        val reason = (res as? AppUpdate.InstallResult.Fail)?.reason ?: "失败"
                        mainHandler.post {
                            progressByUrl[e.url] = "✕ $reason"
                            renderBatchRows()
                        }
                    }
                }
                recomputeCloudMatches()
                cloudBatchRunning = false
                mainHandler.post {
                    subTv.text = "批量更新完成：成功 $okCnt 项，失败 $failCnt 项"
                    renderBatchRows()
                    reloadApps()
                    if (selectedCategory == DrawerCategory.CLOUD) renderCloudPane()
                    toast("云端一键更新完成：成功 $okCnt 项" + if (failCnt > 0) "，失败 $failCnt 项" else "")
                }
            }
        }
    }

    // ==================== 820A 一键优化弹窗 ====================

    private fun showOneClickOptimizeDialog() {
        dismissModal()
        hideKeyboard()
        val p = palette()
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            isClickable = true
            setOnClickListener { dismissModal() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(p.modalBg, p.panelBorder, px(22).toFloat(), px(1))
            setPadding(px(24), px(20), px(24), px(18))
            isClickable = true
        }

        // 标题行
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(context).apply {
            text = if (OemTargetProfile.targetId == "e03") "⚡ 车机一键优化" else "⚡ 820A 车机一键优化"
            setTextColor(p.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(20).toFloat())
            typeface = Typeface.DEFAULT_BOLD
        })
        val summaryView = TextView(context).apply {
            text = "正在扫描已安装系统组件与白名单可清理缓存…"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12).toFloat())
            setPadding(0, px(4), 0, 0)
        }
        titleCol.addView(summaryView)
        head.addView(titleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        head.addView(
            TextView(context).apply {
                text = "✕"
                gravity = Gravity.CENTER
                setTextColor(p.textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(16).toFloat())
                background = roundBg(p.tileBg, p.tileBorder, px(15).toFloat(), px(1))
                setOnClickListener { dismissModal() }
            },
            LinearLayout.LayoutParams(px(32), px(32)),
        )
        card.addView(head, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 快捷预设按钮栏
        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, px(10))
        }
        val btnSafePreset = TextView(context).apply {
            text = "推荐安全精简"
            setTextColor(p.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(14), px(7), px(14), px(7))
            background = roundBg(p.accentSoft, p.accent, px(10).toFloat(), px(1))
        }
        val btnAllPreset = TextView(context).apply {
            text = "全选（含按需项）"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(14), px(7), px(14), px(7))
            background = roundBg(p.tileBg, p.tileBorder, px(10).toFloat(), px(1))
        }
        val btnRestoreAll = TextView(context).apply {
            text = "↺ 一键恢复全部"
            setTextColor(p.warn)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(14), px(7), px(14), px(7))
            background = roundBg(Color.argb(26, 251, 191, 36), p.warn, px(10).toFloat(), px(1))
        }
        presetRow.addView(btnSafePreset, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8) })
        presetRow.addView(btnAllPreset, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8) })
        presetRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        presetRow.addView(btnRestoreAll, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(presetRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        card.addView(View(context).apply { setBackgroundColor(p.divider) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(1)))

        // 可滚动清单容器
        val listScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = true }
        val listHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(10), 0, px(10))
        }
        listScroll.addView(listHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(listScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        card.addView(View(context).apply { setBackgroundColor(p.divider) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(1)).apply { topMargin = px(6) })

        // 底部操作按钮
        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, 0)
        }
        val footNote = TextView(context).apply {
            text = "已自动排除高通底层通信/加密服务与桌面核心组件，随时可一键恢复"
            setTextColor(p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(11).toFloat())
        }
        bottomRow.addView(footNote, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val cancelBtn = TextView(context).apply {
            text = "关闭"
            setTextColor(p.textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(18), px(10), px(18), px(10))
            background = roundBg(p.tileBg, p.tileBorder, px(12).toFloat(), px(1))
            setOnClickListener { dismissModal() }
        }
        val applyBtn = TextView(context).apply {
            text = "一键执行优化"
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(14).toFloat())
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(22), px(10), px(22), px(10))
            background = roundBg(p.accent, p.accent, px(12).toFloat(), 0)
            isEnabled = false
            alpha = 0.55f
        }
        bottomRow.addView(cancelBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = px(10) })
        bottomRow.addView(applyBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(bottomRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        scrim.addView(card, LayoutParams(px(1020), px(700), Gravity.CENTER))
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activeModal = scrim

        // 异步扫描并渲染勾选清单
        val selectedPkgs = LinkedHashSet<String>()
        var cleanJunkChecked = true
        var latestStatuses: List<Oem820aOptimizer.OptPackageStatus> = emptyList()
        var latestJunk = Oem820aOptimizer.JunkScanResult(0L, 0, emptyMap())
        var running = false

        fun renderChecklist() {
            listHost.removeAllViews()

            // 白名单垃圾清理卡片
            val junkRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundBg(
                    if (cleanJunkChecked) p.accentSoft else p.tileBg,
                    if (cleanJunkChecked) p.accent else p.tileBorder,
                    px(14).toFloat(),
                    px(1),
                )
                setPadding(px(14), px(11), px(14), px(11))
                setOnClickListener {
                    if (running) return@setOnClickListener
                    cleanJunkChecked = !cleanJunkChecked
                    renderChecklist()
                }
            }
            junkRow.addView(TextView(context).apply {
                text = if (cleanJunkChecked) "☑" else "☐"
                setTextColor(if (cleanJunkChecked) p.accent else p.textDim)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(18).toFloat())
            }, LinearLayout.LayoutParams(px(30), LayoutParams.WRAP_CONTENT))
            val junkInfo = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            junkInfo.addView(TextView(context).apply {
                text = "清理白名单缓存与残片（APK残片 / OTA诊断日志 / 媒体封面缓存）"
                setTextColor(p.textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(13).toFloat())
                typeface = Typeface.DEFAULT_BOLD
            })
            junkInfo.addView(TextView(context).apply {
                text = "安全白名单规则，严格保留高德离线地图、壁纸与桌面配置 · 当前可释放 ${Oem820aOptimizer.formatBytes(latestJunk.totalBytes)}（${latestJunk.fileCount} 个文件）"
                setTextColor(p.textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(11).toFloat())
                setPadding(0, px(2), 0, 0)
            })
            junkRow.addView(junkInfo, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            listHost.addView(junkRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(12) })

            for (tier in Oem820aOptimizer.OptTier.values()) {
                val items = latestStatuses.filter { it.spec.tier == tier }
                if (items.isEmpty()) continue
                listHost.addView(TextView(context).apply {
                    text = tier.label
                    setTextColor(if (tier == Oem820aOptimizer.OptTier.SAFE) p.accent else p.warn)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12).toFloat())
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(px(4), px(4), 0, px(6))
                })
                for (st in items) {
                    val checked = st.spec.pkg in selectedPkgs
                    val actionable = st.installed && st.enabled
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = roundBg(
                            if (checked && actionable) p.accentSoft else p.tileBg,
                            if (checked && actionable) p.accent else p.tileBorder,
                            px(12).toFloat(),
                            px(1),
                        )
                        setPadding(px(14), px(10), px(14), px(10))
                        alpha = if (st.installed) 1f else 0.45f
                        if (actionable) {
                            setOnClickListener {
                                if (running) return@setOnClickListener
                                if (checked) selectedPkgs.remove(st.spec.pkg) else selectedPkgs.add(st.spec.pkg)
                                renderChecklist()
                            }
                        }
                    }
                    row.addView(TextView(context).apply {
                        text = when {
                            !st.installed -> "—"
                            !st.enabled -> "⊘"
                            checked -> "☑"
                            else -> "☐"
                        }
                        setTextColor(
                            when {
                                !st.installed -> p.textDim
                                !st.enabled -> p.danger
                                checked -> p.accent
                                else -> p.textDim
                            },
                        )
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(17).toFloat())
                    }, LinearLayout.LayoutParams(px(30), LayoutParams.WRAP_CONTENT))

                    val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    textCol.addView(TextView(context).apply {
                        text = "${st.spec.title}   (${st.spec.pkg})"
                        setTextColor(p.textMain)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(13).toFloat())
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val sub = if (st.spec.warning != null) "${st.spec.desc} · ⚠ ${st.spec.warning}" else st.spec.desc
                    textCol.addView(TextView(context).apply {
                        text = sub
                        setTextColor(if (st.spec.warning != null) p.warn else p.textSub)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(11).toFloat())
                        setPadding(0, px(2), 0, 0)
                    })
                    row.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

                    val stateBadge = TextView(context).apply {
                        text = when {
                            !st.installed -> "未安装"
                            !st.enabled -> "已禁用"
                            else -> "运行中"
                        }
                        setTextColor(
                            when {
                                !st.installed -> p.textDim
                                !st.enabled -> p.danger
                                else -> p.accent
                            },
                        )
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(11).toFloat())
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(px(10), px(4), px(10), px(4))
                        background = roundBg(
                            when {
                                !st.installed -> Color.argb(24, 148, 163, 184)
                                !st.enabled -> Color.argb(34, 248, 113, 113)
                                else -> p.accentSoft
                            },
                            Color.TRANSPARENT,
                            px(8).toFloat(),
                            0,
                        )
                    }
                    row.addView(stateBadge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = px(10) })
                    listHost.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(6) })
                }
            }

            val canApply = !running && (selectedPkgs.isNotEmpty() || cleanJunkChecked)
            applyBtn.isEnabled = canApply
            applyBtn.alpha = if (canApply) 1f else 0.45f
            applyBtn.text = if (running) "正在优化…" else "一键执行优化（${selectedPkgs.size} 项）"
        }

        btnSafePreset.setOnClickListener {
            if (running) return@setOnClickListener
            selectedPkgs.clear()
            selectedPkgs.addAll(Oem820aOptimizer.defaultSelectedPackages(latestStatuses))
            cleanJunkChecked = true
            renderChecklist()
        }
        btnAllPreset.setOnClickListener {
            if (running) return@setOnClickListener
            selectedPkgs.clear()
            selectedPkgs.addAll(latestStatuses.filter { it.installed && it.enabled }.map { it.spec.pkg })
            cleanJunkChecked = true
            renderChecklist()
        }
        btnRestoreAll.setOnClickListener {
            if (running) return@setOnClickListener
            running = true
            renderChecklist()
            io.execute {
                val report = Oem820aOptimizer.restoreAllOptimized(appCtx)
                val freshStatuses = Oem820aOptimizer.scanPackageStatuses(appCtx)
                mainHandler.post {
                    running = false
                    latestStatuses = freshStatuses
                    selectedPkgs.clear()
                    selectedPkgs.addAll(Oem820aOptimizer.defaultSelectedPackages(freshStatuses))
                    toast(
                        if (report.enabledCount > 0) "已恢复启用 ${report.enabledCount} 个应用"
                        else "当前没有需要恢复的已禁用优化项",
                    )
                    renderChecklist()
                    reloadApps()
                }
            }
        }
        applyBtn.setOnClickListener {
            if (running) return@setOnClickListener
            val pkgsSnapshot = selectedPkgs.toSet()
            val cleanSnapshot = cleanJunkChecked
            running = true
            renderChecklist()
            io.execute {
                val report = Oem820aOptimizer.applyOptimization(appCtx, pkgsSnapshot, cleanSnapshot)
                val freshStatuses = Oem820aOptimizer.scanPackageStatuses(appCtx)
                val freshJunk = Oem820aOptimizer.scanWhitelistJunk(appCtx)
                mainHandler.post {
                    running = false
                    latestStatuses = freshStatuses
                    latestJunk = freshJunk
                    selectedPkgs.clear()
                    selectedPkgs.addAll(Oem820aOptimizer.defaultSelectedPackages(freshStatuses))
                    val freedText = Oem820aOptimizer.formatBytes(report.freedBytes)
                    toast("优化完成：已禁用 ${report.disabledCount} 项，释放缓存 $freedText")
                    renderChecklist()
                    reloadApps()
                }
            }
        }

        io.execute {
            val statuses = Oem820aOptimizer.scanPackageStatuses(appCtx)
            val junk = Oem820aOptimizer.scanWhitelistJunk(appCtx)
            mainHandler.post {
                if (activeModal !== scrim) return@post
                latestStatuses = statuses
                latestJunk = junk
                selectedPkgs.clear()
                selectedPkgs.addAll(Oem820aOptimizer.defaultSelectedPackages(statuses))
                val installedCnt = statuses.count { it.installed }
                val disabledCnt = statuses.count { it.installed && !it.enabled }
                val actionableCnt = statuses.count { it.installed && it.enabled }
                summaryView.text = "本机匹配 $installedCnt 项 · 运行中 $actionableCnt 项 · 已禁用 $disabledCnt 项 · 可清缓存 ${Oem820aOptimizer.formatBytes(junk.totalBytes)}"
                renderChecklist()
            }
        }
    }

    // ==================== 业务动作 ====================

    private fun launchApp(entry: DrawerAppEntry) {
        hideKeyboard()
        runCatching {
            val pm = appCtx.packageManager
            val intent = if (entry.activityName.isNotBlank()) {
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = ComponentName(entry.pkg, entry.activityName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                }
            } else {
                pm.getLaunchIntentForPackage(entry.pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            if (intent != null) {
                prefs.recordDrawerRecentApp(entry.pkg)
                context.startActivity(intent)
                Logx.i(LogTags.DRAWER, "增强抽屉启动应用", "pkg" to entry.pkg, "label" to entry.label)
                onAppLaunched()
            } else {
                toast("无法启动 ${entry.label}")
            }
        }.onFailure { e ->
            Logx.w(LogTags.DRAWER, "增强抽屉启动应用失败", e, "pkg" to entry.pkg)
            toast("启动失败：${entry.label}")
        }
    }

    private fun togglePin(entry: DrawerAppEntry) {
        val list = prefs.drawerPinnedApps.toMutableList()
        if (entry.pinned) {
            list.remove(entry.pkg)
            toast("已取消置顶 ${entry.label}")
        } else {
            list.remove(entry.pkg)
            list.add(0, entry.pkg)
            toast("已置顶 ${entry.label}")
        }
        prefs.drawerPinnedApps = list
        reloadApps()
    }

    private fun toggleHidden(entry: DrawerAppEntry) {
        val set = prefs.drawerHiddenApps.toMutableSet()
        if (entry.hidden) {
            set.remove(entry.pkg)
            toast("已取消隐藏 ${entry.label}")
        } else {
            set.add(entry.pkg)
            toast("已隐藏 ${entry.label}（可在「已隐藏」中恢复）")
        }
        prefs.drawerHiddenApps = set
        reloadApps()
    }

    private fun reorderApp(entry: DrawerAppEntry, delta: Int) {
        val newOrder = OemDrawerCatalog.movePackageInOrder(
            visiblePkgs = currentVisible.map { it.pkg },
            existingCustomOrder = prefs.appOrder,
            pkg = entry.pkg,
            delta = delta,
        )
        prefs.appOrder = newOrder
        renderGrid()
    }

    private fun setAsHomePipApp(entry: DrawerAppEntry) {
        runCatching {
            appCtx.getSharedPreferences("cardesk_oem_widget_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("oem_pip_app_pkg", entry.pkg)
                .apply()
            Logx.i(LogTags.DRAWER, "设为首页画中画应用", "pkg" to entry.pkg, "label" to entry.label)
            toast("已将「${entry.label}」设为首页画中画应用")
        }.onFailure {
            toast("设置画中画应用失败")
        }
    }

    private fun openAppInfo(pkg: String) {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$pkg")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            toast("无法打开应用信息")
        }
    }

    private fun forceStopApp(entry: DrawerAppEntry) {
        val ok = runCatching {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching false
            am.javaClass.getMethod("forceStopPackage", String::class.java).invoke(am, entry.pkg)
            true
        }.getOrDefault(false)
        if (ok) {
            Logx.i(LogTags.DRAWER, "强行停止应用", "pkg" to entry.pkg)
            toast("已强行停止 ${entry.label}")
        } else {
            toast("无系统权限，无法强行停止 ${entry.label}")
        }
    }

    private fun setAppEnabled(entry: DrawerAppEntry, enabled: Boolean) {
        try {
            val pm = appCtx.packageManager
            pm.setApplicationEnabledSetting(
                entry.pkg,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                0,
            )
            if (enabled && entry.activityName.isNotBlank()) {
                runCatching {
                    pm.setComponentEnabledSetting(
                        ComponentName(entry.pkg, entry.activityName),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            if (!enabled) {
                Oem820aOptimizer.forceStopSilent(appCtx, entry.pkg)
            }
            Logx.i(LogTags.DRAWER, "应用禁用/启用变更", "pkg" to entry.pkg, "enabled" to enabled)
            toast(if (enabled) "已启用 ${entry.label}" else "已禁用 ${entry.label}")
            reloadApps()
        } catch (e: SecurityException) {
            Logx.w(LogTags.DRAWER, "禁用/启用应用无权限", e, "pkg" to entry.pkg)
            toast("缺少系统权限，无法禁用/启用 ${entry.label}")
        } catch (e: IllegalArgumentException) {
            Logx.w(LogTags.DRAWER, "禁用/启用应用不被支持", e, "pkg" to entry.pkg)
            toast("该应用不支持禁用")
        }
    }

    private fun uninstallApp(entry: DrawerAppEntry) {
        val silentOk = SystemOps.uninstallPackage(appCtx, entry.pkg)
        if (silentOk) {
            toast("已提交卸载 ${entry.label}")
            mainHandler.postDelayed({ reloadApps() }, 1200L)
        } else {
            runCatching {
                val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${entry.pkg}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure {
                toast("无法卸载 ${entry.label}")
            }
        }
    }

    // ==================== 数据扫描 ====================

    private fun queryAllApps(): List<DrawerAppEntry> {
        val pm = appCtx.packageManager
        val pinnedSet = prefs.drawerPinnedApps.toSet()
        val hiddenSet = prefs.drawerHiddenApps
        val recentIndexMap = HashMap<String, Int>()
        prefs.drawerRecentApps.forEachIndexed { idx, pkg -> recentIndexMap[pkg] = idx }

        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        val resolves: List<ResolveInfo> = runCatching {
            pm.queryIntentActivities(mainIntent, flags)
        }.getOrElse {
            pm.queryIntentActivities(mainIntent, 0)
        }

        val byPkg = LinkedHashMap<String, DrawerAppEntry>()
        for (ri in resolves) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName ?: continue
            // 跳过原厂桌面自身（仅保留我们的 OemSettingsActivity 入口）
            if (pkg == appCtx.packageName && ai.name != "com.cardesk.launcher.oem.OemSettingsActivity") {
                continue
            }
            if (byPkg.containsKey(pkg)) continue
            val appInfo = ai.applicationInfo
            val isSys = ((appInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = runCatching { ri.loadLabel(pm)?.toString()?.trim() }.getOrNull().orEmpty().ifEmpty { pkg }
            val enabled = isAppEnabled(pm, pkg, ai.name)
            val cat = OemDrawerCatalog.classifyCategory(pkg, label, isSys)
            byPkg[pkg] = DrawerAppEntry(
                pkg = pkg,
                activityName = ai.name.orEmpty(),
                label = label,
                category = cat,
                isSystemApp = isSys,
                enabled = enabled,
                pinned = pkg in pinnedSet,
                hidden = pkg in hiddenSet,
                recentIndex = recentIndexMap[pkg] ?: -1,
            )
        }

        // 兜底扫入已禁用但未被 queryIntentActivities 返回的包（部分 ROM 禁用整包后不返回 launcher resolve）
        runCatching {
            val installed = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
            for (info in installed) {
                val pkg = info.packageName ?: continue
                if (byPkg.containsKey(pkg) || pkg == appCtx.packageName) continue
                val state = runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                val disabled = !info.enabled ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                    state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                if (!disabled) continue
                val label = runCatching { pm.getApplicationLabel(info).toString().trim() }.getOrNull().orEmpty().ifEmpty { pkg }
                val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                byPkg[pkg] = DrawerAppEntry(
                    pkg = pkg,
                    activityName = "",
                    label = label,
                    category = OemDrawerCatalog.classifyCategory(pkg, label, isSys),
                    isSystemApp = isSys,
                    enabled = false,
                    pinned = false,
                    hidden = false,
                    recentIndex = -1,
                )
            }
        }

        return byPkg.values.toList()
    }

    private fun isAppEnabled(pm: PackageManager, pkg: String, activityName: String?): Boolean {
        val appState = runCatching { pm.getApplicationEnabledSetting(pkg) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val appOk = appState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
            appState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        if (!appOk) return false
        if (activityName.isNullOrBlank()) return true
        val compState = runCatching { pm.getComponentEnabledSetting(ComponentName(pkg, activityName)) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        return compState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
            compState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    private fun loadIconCached(entry: DrawerAppEntry): Drawable? {
        iconCache[entry.pkg]?.let { return it }
        val d = runCatching {
            val pm = appCtx.packageManager
            if (entry.activityName.isNotBlank()) {
                pm.getActivityIcon(ComponentName(entry.pkg, entry.activityName))
            } else {
                pm.getApplicationIcon(entry.pkg)
            }
        }.getOrNull() ?: runCatching { appCtx.packageManager.getApplicationIcon(entry.pkg) }.getOrNull()
        if (d != null) iconCache[entry.pkg] = d
        return d
    }

    private fun hideKeyboard() {
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private fun roundBg(fill: Int, stroke: Int, radiusPx: Float, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokePx > 0 && stroke != Color.TRANSPARENT) {
                setStroke(strokePx, stroke)
            }
        }

    private fun px(dp: Int): Int {
        val w = resources.displayMetrics.widthPixels
        val scale = if (w > 0) (w / 1920f).coerceIn(0.65f, 1.5f) else resources.displayMetrics.density
        return (dp * scale).toInt().coerceAtLeast(1)
    }

    companion object {
        private const val GRID_COLUMNS = 4
    }
}
