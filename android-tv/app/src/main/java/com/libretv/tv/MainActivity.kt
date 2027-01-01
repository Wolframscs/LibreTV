package com.libretv.tv

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class Tab(val label: String) {
        HOT("🔥 热榜"),
        MOVIE("🎬 电影"),
        TV("📺 剧集"),
        ANIME("✨ 动漫"),
        VARIETY("🎤 综艺"),
        SEARCH("🔍 搜索"),
        HISTORY("🕒 历史"),
        FAVORITES("⭐ 收藏"),
        SETTINGS("⚙ 设置")
    }

    private data class HotListOption(val id: String, val label: String)

    private val hotListOptions = listOf(
        HotListOption("tencent_tv", "腾讯热播剧"),
        HotListOption("iqiyi_tv", "爱奇艺热播剧"),
        HotListOption("youku_tv", "优酷热播剧"),
        HotListOption("mango_tv", "芒果TV热播剧"),
        HotListOption("tencent_anime", "腾讯国漫"),
        HotListOption("youku_anime", "优酷动漫"),
        HotListOption("iqiyi_anime", "爱奇艺动漫"),
        HotListOption("mango_anime", "芒果动漫"),
        HotListOption("mango_variety", "芒果热门综艺"),
        HotListOption("tencent_movie", "腾讯热播电影"),
        HotListOption("iqiyi_movie", "爱奇艺电影"),
        HotListOption("douban_tv_chinese", "豆瓣国产剧榜"),
        HotListOption("douban_movie_weekly", "豆瓣电影周榜"),
        HotListOption("douban_tv_global", "豆瓣海外剧榜"),
        HotListOption("douban_show_chinese", "豆瓣国内综艺"),
        HotListOption("baidu_teleplay", "百度热播剧")
    )

    private val animeListOptions = listOf(
        HotListOption("tencent_anime", "腾讯国漫"),
        HotListOption("youku_anime", "优酷动漫"),
        HotListOption("iqiyi_anime", "爱奇艺动漫"),
        HotListOption("mango_anime", "芒果动漫"),
        HotListOption("douban_anime", "豆瓣日漫")
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loadJob: Job? = null
    private var sources: List<SourceConfig> = emptyList()

    private var currentTab: Tab = Tab.HOT
    private var currentHotListId: String = "tencent_tv"
    private var currentAnimeListId: String = "tencent_anime"
    private var activeHotListId: String? = "tencent_tv"
    private var activeDoubanTab: Tab? = null
    private var hotListPage: Int = 1
    private var hotListHasMore: Boolean = true
    private var doubanHasMore: Boolean = true
    private var isLoadingMore: Boolean = false
    private val loadedTitles = HashSet<String>()
    private var lastSearchKeyword: String = ""
    private var doubanPageStart: Int = 0
    private val currentCards = mutableListOf<PosterCard>()
    private var lastBackPressedMs = 0L

    private val tabButtons = mutableMapOf<Tab, Button>()
    private val hotListButtons = mutableMapOf<String, Button>()
    private val animeListButtons = mutableMapOf<String, Button>()
    private lateinit var hotListScroll: HorizontalScrollView
    private lateinit var animeListScroll: HorizontalScrollView
    private lateinit var statusBanner: TextView
    private lateinit var actionBarRow: LinearLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyView: TextView
    private lateinit var adapter: PosterAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sources = LocalStore.getSources(this)
        setContentView(buildRootLayout())

        // 首次启动先同步服务端预置点播源，然后加载首页推荐
        bootstrapAndLoad()
    }

    override fun onResume() {
        super.onResume()
        // 从播放页/详情页返回时刷新历史记录与收藏列表
        if (currentTab == Tab.HISTORY) showHistoryTab()
        else if (currentTab == Tab.FAVORITES) showFavoritesTab()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildRootLayout(): View {
        val pad = TvUi.dp(this, 20)
        val gap = TvUi.dp(this, 10)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TvUi.BG_ROOT)
            setPadding(pad, TvUi.dp(this@MainActivity, 14), pad, TvUi.dp(this@MainActivity, 12))
        }

        // 顶部栏：品牌名 + 导航 Tab
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val brand = TextView(this).apply {
            text = "LibreTV"
            setTextColor(TvUi.TEXT_PRIMARY)
            textSize = TvUi.sp(this@MainActivity, 21f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, TvUi.dp(this@MainActivity, 18), 0)
        }
        topRow.addView(brand)

        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
        }
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        Tab.values().forEach { tab ->
            val btn = Button(this).apply {
                text = tab.label
                isAllCaps = false
                textSize = TvUi.sp(this@MainActivity, 14f)
                setTextColor(TvUi.TEXT_PRIMARY)
                background = TvUi.tvButtonBg(this@MainActivity, active = tab == currentTab)
                setPadding(TvUi.dp(this@MainActivity, 14), TvUi.dp(this@MainActivity, 8), TvUi.dp(this@MainActivity, 14), TvUi.dp(this@MainActivity, 8))
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                isFocusable = true
                TvUi.attachFocusScale(this, 1.06f)
                setOnClickListener { onTabClicked(tab) }
            }
            tabButtons[tab] = btn
            tabRow.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
        }
        tabScroll.addView(tabRow)
        topRow.addView(tabScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(topRow)

        // 平台热榜子分类栏（腾讯/爱奇艺/优酷/芒果TV/豆瓣/百度，仅在「热榜」Tab 显示）
        val hotSubRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@MainActivity, 8), 0, TvUi.dp(this@MainActivity, 2))
        }
        val subGap = TvUi.dp(this, 8)
        hotListOptions.forEach { opt ->
            val btn = Button(this).apply {
                text = opt.label
                isAllCaps = false
                textSize = TvUi.sp(this@MainActivity, 13f)
                setTextColor(TvUi.TEXT_PRIMARY)
                background = TvUi.tvButtonBg(this@MainActivity, active = opt.id == currentHotListId)
                setPadding(
                    TvUi.dp(this@MainActivity, 12),
                    TvUi.dp(this@MainActivity, 5),
                    TvUi.dp(this@MainActivity, 12),
                    TvUi.dp(this@MainActivity, 5)
                )
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                isFocusable = true
                TvUi.attachFocusScale(this, 1.05f)
                setOnClickListener {
                    currentHotListId = opt.id
                    refreshHotListStyles()
                    loadHotListTab(opt.id)
                }
            }
            hotListButtons[opt.id] = btn
            hotSubRow.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = subGap })
        }
        hotListScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            visibility = if (currentTab == Tab.HOT) View.VISIBLE else View.GONE
            addView(hotSubRow)
        }
        root.addView(hotListScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // 动漫专区子分类栏（腾讯国漫 / 优酷动漫 / 爱奇艺动漫 / 芒果动漫 / 豆瓣日漫，仅在「动漫」Tab 显示）
        val animeSubRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@MainActivity, 8), 0, TvUi.dp(this@MainActivity, 2))
        }
        animeListOptions.forEach { opt ->
            val btn = Button(this).apply {
                text = opt.label
                isAllCaps = false
                textSize = TvUi.sp(this@MainActivity, 13f)
                setTextColor(TvUi.TEXT_PRIMARY)
                background = TvUi.tvButtonBg(this@MainActivity, active = opt.id == currentAnimeListId)
                setPadding(
                    TvUi.dp(this@MainActivity, 12),
                    TvUi.dp(this@MainActivity, 5),
                    TvUi.dp(this@MainActivity, 12),
                    TvUi.dp(this@MainActivity, 5)
                )
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                isFocusable = true
                TvUi.attachFocusScale(this, 1.05f)
                setOnClickListener {
                    currentAnimeListId = opt.id
                    refreshAnimeListStyles()
                    if (opt.id == "douban_anime") loadDoubanTab(Tab.ANIME, append = false)
                    else loadHotListTab(opt.id)
                }
            }
            animeListButtons[opt.id] = btn
            animeSubRow.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = subGap })
        }
        animeListScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            visibility = if (currentTab == Tab.ANIME) View.VISIBLE else View.GONE
            addView(animeSubRow)
        }
        root.addView(animeListScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // 次级状态/快捷操作栏（例如搜索关键词、清空历史、加载更多）
        actionBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@MainActivity, 10), 0, TvUi.dp(this@MainActivity, 8))
        }
        statusBanner = TextView(this).apply {
            setTextColor(TvUi.TEXT_SECONDARY)
            textSize = TvUi.sp(this@MainActivity, 13f)
            text = if (LocalStore.isStandaloneMode(this@MainActivity)) {
                "单机直连模式（无需电脑）· 正在加载热榜..."
            } else {
                "正在连接 ${LocalStore.getServerUrl(this@MainActivity)} ..."
            }
        }
        actionBarRow.addView(statusBanner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actionBarRow)

        // 内容区（海报网格 + 加载中 + 空态）
        val contentFrame = FrameLayout(this)

        val fontScale = LocalStore.getFontScale(this)
        val spanCount = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            if (fontScale >= 1.45f) 4 else 5
        } else {
            if (fontScale >= 1.45f) 2 else 3
        }
        adapter = PosterAdapter(currentCards) { card -> onCardClicked(card) }
        val gridLayoutManager = GridLayoutManager(this@MainActivity, spanCount)
        recyclerView = RecyclerView(this).apply {
            layoutManager = gridLayoutManager
            adapter = this@MainActivity.adapter
            clipToPadding = false
            setPadding(0, TvUi.dp(this@MainActivity, 4), 0, TvUi.dp(this@MainActivity, 24))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || isLoadingMore) return
                    val total = gridLayoutManager.itemCount
                    if (total <= 0) return
                    val lastVisible = gridLayoutManager.findLastVisibleItemPosition()
                    // 滚动到倒数第 2 行时自动触发下一页加载
                    if (lastVisible >= total - spanCount * 2) {
                        triggerAutoNextPage()
                    }
                }
            })
        }

        progressBar = ProgressBar(this).apply {
            visibility = View.GONE
        }

        emptyView = TextView(this).apply {
            setTextColor(TvUi.TEXT_SECONDARY)
            textSize = TvUi.sp(this@MainActivity, 16f)
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(pad, pad, pad, pad)
        }

        contentFrame.addView(recyclerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        contentFrame.addView(progressBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))
        contentFrame.addView(emptyView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        root.addView(contentFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        return root
    }

    private fun refreshTabStyles() {
        tabButtons.forEach { (tab, btn) ->
            btn.background = TvUi.tvButtonBg(this, active = tab == currentTab)
        }
        if (::hotListScroll.isInitialized) {
            hotListScroll.visibility = if (currentTab == Tab.HOT) View.VISIBLE else View.GONE
        }
        if (::animeListScroll.isInitialized) {
            animeListScroll.visibility = if (currentTab == Tab.ANIME) View.VISIBLE else View.GONE
        }
    }

    private fun refreshHotListStyles() {
        hotListButtons.forEach { (id, btn) ->
            btn.background = TvUi.tvButtonBg(this, active = id == currentHotListId)
        }
    }

    private fun refreshAnimeListStyles() {
        animeListButtons.forEach { (id, btn) ->
            btn.background = TvUi.tvButtonBg(this, active = id == currentAnimeListId)
        }
    }

    private fun setActionButtons(vararg buttons: Pair<String, () -> Unit>) {
        // 保留第 0 个 statusBanner，移除旧的快捷按钮
        while (actionBarRow.childCount > 1) {
            actionBarRow.removeViewAt(1)
        }
        val gap = TvUi.dp(this, 8)
        buttons.forEach { (label, action) ->
            val btn = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = TvUi.sp(this@MainActivity, 13f)
                setTextColor(TvUi.TEXT_PRIMARY)
                background = TvUi.tvButtonBg(this@MainActivity)
                setPadding(TvUi.dp(this@MainActivity, 12), TvUi.dp(this@MainActivity, 5), TvUi.dp(this@MainActivity, 12), TvUi.dp(this@MainActivity, 5))
                minHeight = 0
                minimumHeight = 0
                isFocusable = true
                TvUi.attachFocusScale(this, 1.05f)
                setOnClickListener { action() }
            }
            actionBarRow.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = gap })
        }
    }

    private fun bootstrapAndLoad() {
        scope.launch {
            if (LocalStore.isStandaloneMode(this@MainActivity)) {
                sources = LocalStore.getSources(this@MainActivity)
                statusBanner.text = "单机直连模式（无需电脑）· 共 ${sources.size} 个播放源"
                loadHotListTab(currentHotListId)
                return@launch
            }
            val server = LocalStore.getServerUrl(this@MainActivity)
            try {
                val remoteSources = LibreTvApi.fetchSources(this@MainActivity)
                if (remoteSources.isNotEmpty()) {
                    sources = remoteSources
                    LocalStore.saveSources(this@MainActivity, remoteSources)
                }
                statusBanner.text = "已连接 $server · 共 ${sources.size} 个播放源"
                loadHotListTab(currentHotListId)
            } catch (e: Exception) {
                statusBanner.text = "连接失败：${e.message}"
                emptyView.text = "无法连接到 LibreTV 服务器（$server）\n${e.message}\n\n可切换为「单机直连（无需电脑）」或修改服务器地址"
                emptyView.visibility = View.VISIBLE
                setActionButtons(
                    "切换单机直连" to {
                        LocalStore.setStandaloneMode(this@MainActivity, true)
                        bootstrapAndLoad()
                    },
                    "重试连接" to { bootstrapAndLoad() },
                    "修改地址" to { showServerUrlDialog() }
                )
            }
        }
    }

    private fun onTabClicked(tab: Tab) {
        when (tab) {
            Tab.SETTINGS -> {
                showSettingsDialog()
                return
            }
            Tab.SEARCH -> {
                currentTab = Tab.SEARCH
                refreshTabStyles()
                showSearchDialog()
                return
            }
            Tab.HISTORY -> {
                currentTab = Tab.HISTORY
                refreshTabStyles()
                showHistoryTab()
            }
            Tab.FAVORITES -> {
                currentTab = Tab.FAVORITES
                refreshTabStyles()
                showFavoritesTab()
            }
            Tab.HOT -> {
                currentTab = Tab.HOT
                refreshTabStyles()
                refreshHotListStyles()
                loadHotListTab(currentHotListId)
            }
            Tab.ANIME -> {
                currentTab = Tab.ANIME
                refreshTabStyles()
                refreshAnimeListStyles()
                if (currentAnimeListId == "douban_anime") loadDoubanTab(Tab.ANIME, append = false)
                else loadHotListTab(currentAnimeListId)
            }
            Tab.MOVIE, Tab.TV, Tab.VARIETY -> {
                currentTab = tab
                refreshTabStyles()
                loadDoubanTab(tab, append = false)
            }
        }
    }

    private fun triggerAutoNextPage() {
        if (isLoadingMore) return
        val hotId = activeHotListId
        val dbTab = activeDoubanTab
        when {
            hotId != null && hotListHasMore && LibreTvApi.supportsHotListPaging(hotId) -> {
                loadHotListTab(hotId, append = true)
            }
            dbTab != null && doubanHasMore -> {
                loadDoubanTab(dbTab, append = true)
            }
        }
    }

    private fun loadHotListTab(listId: String, append: Boolean = false) {
        if (append && (isLoadingMore || !hotListHasMore)) return
        if (!append) {
            loadJob?.cancel()
            activeHotListId = listId
            activeDoubanTab = null
            hotListPage = 1
            hotListHasMore = LibreTvApi.supportsHotListPaging(listId)
            loadedTitles.clear()
            currentCards.clear()
            adapter.notifyDataSetChanged()
            progressBar.visibility = View.VISIBLE
        }

        val targetPage = if (append) hotListPage + 1 else 1
        val label = hotListOptions.firstOrNull { it.id == listId }?.label
            ?: animeListOptions.firstOrNull { it.id == listId }?.label
            ?: "影视热榜"

        isLoadingMore = true
        emptyView.visibility = View.GONE
        statusBanner.text = if (append) "🔥 $label · 正在自动加载第 $targetPage 页..." else "🔥 $label · 加载中..."
        if (LibreTvApi.supportsHotListPaging(listId)) {
            setActionButtons(
                "下一页" to { loadHotListTab(listId, append = true) },
                "刷新" to { loadHotListTab(listId, append = false) }
            )
        } else {
            setActionButtons("刷新榜单" to { loadHotListTab(listId, append = false) })
        }

        loadJob = scope.launch {
            try {
                val items = LibreTvApi.fetchHotList(this@MainActivity, listId, page = targetPage)
                val fresh = items.filter { loadedTitles.add(it.title) }
                if (fresh.isEmpty()) {
                    hotListHasMore = false
                    if (append) {
                        Toast.makeText(this@MainActivity, "已加载全部内容", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    hotListPage = targetPage
                    val startRank = currentCards.size
                    val cards = fresh.mapIndexed { idx, item ->
                        val badge = when {
                            item.rating.isBlank() -> ""
                            item.rating.toDoubleOrNull() != null -> "★ ${item.rating}"
                            else -> item.rating
                        }
                        PosterCard(
                            title = item.title,
                            cover = LibreTvApi.proxyUrl(this@MainActivity, item.cover),
                            badgeTopRight = badge,
                            subtitle = "TOP ${startRank + idx + 1} · $label",
                            doubanItem = item
                        )
                    }
                    currentCards.addAll(cards)
                    if (append) adapter.notifyItemRangeInserted(startRank, cards.size)
                    else adapter.notifyDataSetChanged()
                }

                val modeTag = if (LocalStore.isStandaloneMode(this@MainActivity)) "单机直连" else "服务端"
                val pageHint = if (hotListHasMore) " · 向下滑动自动翻页" else " · 已全部加载"
                statusBanner.text = "🔥 $label · 第 $hotListPage 页 共 ${currentCards.size} 部（$modeTag$pageHint）"
                if (currentCards.isEmpty()) {
                    emptyView.text = "当前榜单暂无数据，请切换其他平台榜单或重试"
                    emptyView.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                statusBanner.text = "$label 加载失败：${e.message}"
                if (currentCards.isEmpty()) {
                    emptyView.text = "$label 加载失败：${e.message}\n请检查网络连接，或切换其他平台榜单"
                    emptyView.visibility = View.VISIBLE
                }
            } finally {
                isLoadingMore = false
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun loadDoubanTab(tab: Tab, append: Boolean) {
        if (append && (isLoadingMore || !doubanHasMore)) return
        if (!append) {
            loadJob?.cancel()
            activeHotListId = null
            activeDoubanTab = tab
            doubanPageStart = 0
            doubanHasMore = true
            loadedTitles.clear()
            currentCards.clear()
            adapter.notifyDataSetChanged()
            progressBar.visibility = View.VISIBLE
        }
        val (type, tag) = when (tab) {
            Tab.MOVIE -> "movie" to "热门"
            Tab.TV -> "tv" to "热门"
            Tab.ANIME -> "tv" to "日本动画"
            Tab.VARIETY -> "tv" to "综艺"
            else -> "movie" to "热门"
        }

        isLoadingMore = true
        emptyView.visibility = View.GONE
        statusBanner.text = if (append) "${tab.label} · 正在加载下一页..." else "${tab.label} · 加载中..."
        setActionButtons("下一页" to { loadDoubanTab(tab, append = true) })

        loadJob = scope.launch {
            try {
                val items = LibreTvApi.fetchDouban(this@MainActivity, type, tag, doubanPageStart, 25)
                doubanPageStart += items.size
                val fresh = items.filter { loadedTitles.add(it.title) }
                if (fresh.isEmpty()) {
                    doubanHasMore = false
                } else {
                    val cards = fresh.map { item ->
                        PosterCard(
                            title = item.title,
                            cover = LibreTvApi.proxyUrl(this@MainActivity, item.cover),
                            badgeTopRight = if (item.rating.isNotBlank()) "★ ${item.rating}" else "",
                            subtitle = if (item.isTv) "剧集" else "电影",
                            doubanItem = item
                        )
                    }
                    val startPos = currentCards.size
                    currentCards.addAll(cards)
                    if (append) adapter.notifyItemRangeInserted(startPos, cards.size)
                    else adapter.notifyDataSetChanged()
                }

                val moreHint = if (doubanHasMore) " · 向下滑动自动翻页" else " · 已全部加载"
                statusBanner.text = "${tab.label} · 已加载 ${currentCards.size} 部$moreHint"
                if (currentCards.isEmpty()) {
                    emptyView.text = "暂无推荐内容，请按「重试」或直接搜索影片"
                    emptyView.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                statusBanner.text = "加载推荐失败：${e.message}"
                if (currentCards.isEmpty()) {
                    emptyView.text = "加载推荐失败：${e.message}\n你仍可以直接点击「搜索」找片"
                    emptyView.visibility = View.VISIBLE
                }
            } finally {
                isLoadingMore = false
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = "输入电影/剧集名称（支持遥控器语音键）"
            setText(lastSearchKeyword)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("搜索影片")
            .setView(input)
            .setPositiveButton("搜索") { _, _ ->
                val kw = input.text.toString().trim()
                if (kw.isNotEmpty()) performSearch(kw)
            }
            .setNegativeButton("取消", null)
            .create()

        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val kw = input.text.toString().trim()
                if (kw.isNotEmpty()) {
                    dialog.dismiss()
                    performSearch(kw)
                }
                true
            } else false
        }

        dialog.show()
    }

    private fun performSearch(keyword: String) {
        loadJob?.cancel()
        activeHotListId = null
        activeDoubanTab = null
        lastSearchKeyword = keyword
        currentCards.clear()
        adapter.notifyDataSetChanged()
        progressBar.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        statusBanner.text = "正在聚合搜索并测速「$keyword」..."
        setActionButtons("重新搜索" to { showSearchDialog() })

        loadJob = scope.launch {
            try {
                if (sources.isEmpty()) {
                    sources = LibreTvApi.fetchSources(this@MainActivity)
                    LocalStore.saveSources(this@MainActivity, sources)
                }
                val list = LibreTvApi.search(this@MainActivity, keyword, sources)
                val cards = list.map { item ->
                    val sig = TvUi.formatSignal(item.latencyMs)
                    val badge = if (sig.isNotBlank()) "${item.sourceName} · $sig" else item.sourceName
                    PosterCard(
                        title = item.name,
                        cover = if (item.pic.isNotBlank()) LibreTvApi.proxyUrl(this@MainActivity, item.pic) else "",
                        badgeTopRight = badge,
                        subtitle = listOf(item.year, item.remarks).filter { it.isNotBlank() }.joinToString(" · "),
                        searchItem = item
                    )
                }
                currentCards.addAll(cards)
                adapter.notifyDataSetChanged()
                statusBanner.text = "搜索「$keyword」· 共 ${cards.size} 条（已按信号速度从快到慢排序）"
                if (cards.isEmpty()) {
                    emptyView.text = "未找到「$keyword」相关资源，请换个关键词重试"
                    emptyView.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                statusBanner.text = "搜索失败：${e.message}"
                emptyView.text = "搜索失败：${e.message}"
                emptyView.visibility = View.VISIBLE
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun showHistoryTab() {
        loadJob?.cancel()
        activeHotListId = null
        activeDoubanTab = null
        progressBar.visibility = View.GONE
        val history = LocalStore.getHistory(this)
        currentCards.clear()
        currentCards.addAll(history.map { h ->
            val progressText = buildString {
                if (h.totalEpisodes > 1) append("第${h.episodeIndex + 1}集 ")
                append(TvUi.formatDuration(h.positionMs))
                if (h.durationMs > 0) append("/${TvUi.formatDuration(h.durationMs)}")
            }
            PosterCard(
                title = h.title,
                cover = if (h.pic.isNotBlank()) LibreTvApi.proxyUrl(this, h.pic) else "",
                badgeTopRight = h.sourceName,
                subtitle = progressText,
                historyItem = h
            )
        })
        adapter.notifyDataSetChanged()
        statusBanner.text = "观看历史 · 共 ${history.size} 条（点击直接续播）"
        setActionButtons(
            "清空历史" to {
                AlertDialog.Builder(this)
                    .setTitle("清空观看历史")
                    .setMessage("确定要清空全部观看历史与播放进度吗？")
                    .setPositiveButton("确定") { _, _ ->
                        LocalStore.clearHistory(this)
                        showHistoryTab()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        )
        if (history.isEmpty()) {
            emptyView.text = "暂无观看历史，看过的影片会自动记录在这里"
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
        }
    }

    private fun showFavoritesTab() {
        loadJob?.cancel()
        activeHotListId = null
        activeDoubanTab = null
        progressBar.visibility = View.GONE
        val favs = LocalStore.getFavorites(this)
        currentCards.clear()
        currentCards.addAll(favs.map { f ->
            PosterCard(
                title = f.title,
                cover = if (f.pic.isNotBlank()) LibreTvApi.proxyUrl(this, f.pic) else "",
                badgeTopRight = f.sourceName,
                subtitle = listOf(f.year, f.remarks).filter { it.isNotBlank() }.joinToString(" · "),
                favoriteItem = f
            )
        })
        adapter.notifyDataSetChanged()
        statusBanner.text = "我的收藏 · 共 ${favs.size} 部"
        setActionButtons()
        if (favs.isEmpty()) {
            emptyView.text = "暂无收藏影片，在影片详情页或播放菜单点击「收藏」即可加入"
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
        }
    }

    private fun onCardClicked(card: PosterCard) {
        when {
            card.searchItem != null -> {
                val s = card.searchItem
                openDetail(
                    sourceKey = s.sourceKey,
                    sourceName = s.sourceName,
                    sourceUrl = s.sourceUrl.ifBlank { sources.firstOrNull { it.key == s.sourceKey }?.url ?: "" },
                    vodId = s.vodId,
                    title = s.name,
                    cover = s.pic,
                    remarks = s.remarks,
                    year = s.year
                )
            }
            card.historyItem != null -> {
                val h = card.historyItem
                openDetail(
                    sourceKey = h.sourceKey,
                    sourceName = h.sourceName,
                    sourceUrl = h.sourceUrl.ifBlank { sources.firstOrNull { it.key == h.sourceKey }?.url ?: "" },
                    vodId = h.vodId,
                    title = h.title,
                    cover = h.pic,
                    remarks = "",
                    year = ""
                )
            }
            card.favoriteItem != null -> {
                val f = card.favoriteItem
                openDetail(
                    sourceKey = f.sourceKey,
                    sourceName = f.sourceName,
                    sourceUrl = f.sourceUrl.ifBlank { sources.firstOrNull { it.key == f.sourceKey }?.url ?: "" },
                    vodId = f.vodId,
                    title = f.title,
                    cover = f.pic,
                    remarks = f.remarks,
                    year = f.year
                )
            }
            card.doubanItem != null -> {
                // 豆瓣卡片：自动在所有已配置源里搜索匹配该片，直接进详情页
                resolveDoubanAndOpen(card.doubanItem)
            }
        }
    }

    private fun resolveDoubanAndOpen(item: DoubanItem) {
        Toast.makeText(this, "正在匹配「${item.title}」的播放源...", Toast.LENGTH_SHORT).show()
        progressBar.visibility = View.VISIBLE
        scope.launch {
            try {
                if (sources.isEmpty()) {
                    sources = LibreTvApi.fetchSources(this@MainActivity)
                    LocalStore.saveSources(this@MainActivity, sources)
                }
                val results = LibreTvApi.search(this@MainActivity, item.title, sources)
                val trimmed = item.title.trim()
                val best = results.firstOrNull { it.name.trim() == trimmed }
                    ?: results.firstOrNull { it.name.trim().startsWith(trimmed) }
                    ?: results.firstOrNull()

                if (best == null) {
                    Toast.makeText(this@MainActivity, "暂未找到「${item.title}」的可用播放源", Toast.LENGTH_LONG).show()
                } else {
                    val sig = TvUi.formatSignal(best.latencyMs)
                    if (sig.isNotBlank()) {
                        Toast.makeText(this@MainActivity, "已优选信号最佳源：${best.sourceName}（$sig）", Toast.LENGTH_SHORT).show()
                    }
                    openDetail(
                        sourceKey = best.sourceKey,
                        sourceName = best.sourceName,
                        sourceUrl = best.sourceUrl.ifBlank { sources.firstOrNull { it.key == best.sourceKey }?.url ?: "" },
                        vodId = best.vodId,
                        title = best.name.ifBlank { item.title },
                        cover = best.pic.ifBlank { item.cover },
                        remarks = best.remarks,
                        year = best.year
                    )
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "匹配播放源失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun openDetail(
        sourceKey: String,
        sourceName: String,
        sourceUrl: String,
        vodId: String,
        title: String,
        cover: String,
        remarks: String,
        year: String
    ) {
        val intent = Intent(this, DetailActivity::class.java).apply {
            putExtra("sourceKey", sourceKey)
            putExtra("sourceName", sourceName)
            putExtra("sourceUrl", sourceUrl)
            putExtra("vodId", vodId)
            putExtra("title", title)
            putExtra("cover", cover)
            putExtra("remarks", remarks)
            putExtra("year", year)
        }
        startActivity(intent)
    }

    private fun showSettingsDialog() {
        val pref = LocalStore.getPlayerPrefs(this)
        val cacheMb = String.format(Locale.US, "%.1f MB", LocalStore.getCacheSizeBytes(this) / (1024.0 * 1024.0))
        val standalone = LocalStore.isStandaloneMode(this)
        val server = LocalStore.getServerUrl(this)
        val fontLabel = LocalStore.getFontScaleLabel(this)

        val items = arrayOf(
            "🔤 字体大小：$fontLabel",
            "🌐 运行模式：${if (standalone) "单机直连（无需电脑）" else "电脑服务端模式"}",
            "📡 点播源管理与测速（当前 ${sources.size} 个）",
            "📶 自动切换最佳信号源：${if (pref.autoSwitchBestSource) "开启" else "关闭"}",
            "🖥 服务器地址（仅服务端模式用）：$server",
            "⏭ 自动连播下一集：${if (pref.autoPlayNext) "开启" else "关闭"}",
            "⏩ 默认跳过片头：${if (pref.skipIntroSec > 0) "${pref.skipIntroSec} 秒" else "关闭"}",
            "⏪ 默认跳过片尾：${if (pref.skipOutroSec > 0) "提前 ${pref.skipOutroSec} 秒切集" else "关闭"}",
            "⚡ 默认倍速：${pref.defaultSpeed}x",
            "🧹 清理海报图片缓存（当前占用：$cacheMb）",
            "ℹ 关于缓存位置说明"
        )

        AlertDialog.Builder(this)
            .setTitle("LibreTV 设置（v${BuildConfig.VERSION_NAME}）")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showFontScaleDialog()
                    1 -> {
                        val next = !standalone
                        LocalStore.setStandaloneMode(this, next)
                        Toast.makeText(
                            this,
                            if (next) "已切换为单机直连模式（无需电脑）" else "已切换为电脑服务端模式",
                            Toast.LENGTH_SHORT
                        ).show()
                        bootstrapAndLoad()
                    }
                    2 -> showSourcesManageDialog()
                    3 -> {
                        LocalStore.savePlayerPrefs(this, pref.copy(autoSwitchBestSource = !pref.autoSwitchBestSource))
                        Toast.makeText(this, "已更新自动切源设置", Toast.LENGTH_SHORT).show()
                        showSettingsDialog()
                    }
                    4 -> showServerUrlDialog()
                    5 -> {
                        LocalStore.savePlayerPrefs(this, pref.copy(autoPlayNext = !pref.autoPlayNext))
                        Toast.makeText(this, "已更新自动连播设置", Toast.LENGTH_SHORT).show()
                        showSettingsDialog()
                    }
                    6 -> {
                        val options = arrayOf("关闭 (0秒)", "30 秒", "60 秒", "90 秒", "120 秒")
                        val values = intArrayOf(0, 30, 60, 90, 120)
                        AlertDialog.Builder(this)
                            .setTitle("默认跳过片头")
                            .setItems(options) { _, i ->
                                LocalStore.savePlayerPrefs(this, pref.copy(skipIntroSec = values[i]))
                                showSettingsDialog()
                            }.show()
                    }
                    7 -> {
                        val options = arrayOf("关闭 (0秒)", "提前 60 秒", "提前 90 秒", "提前 120 秒", "提前 150 秒")
                        val values = intArrayOf(0, 60, 90, 120, 150)
                        AlertDialog.Builder(this)
                            .setTitle("默认跳过片尾")
                            .setItems(options) { _, i ->
                                LocalStore.savePlayerPrefs(this, pref.copy(skipOutroSec = values[i]))
                                showSettingsDialog()
                            }.show()
                    }
                    8 -> {
                        val options = arrayOf("0.75x", "1.0x（正常）", "1.25x", "1.5x", "2.0x")
                        val values = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                        AlertDialog.Builder(this)
                            .setTitle("默认播放倍速")
                            .setItems(options) { _, i ->
                                LocalStore.savePlayerPrefs(this, pref.copy(defaultSpeed = values[i]))
                                showSettingsDialog()
                            }.show()
                    }
                    9 -> {
                        LocalStore.clearAllCache(this)
                        Toast.makeText(this, "已清理全部本地缓存", Toast.LENGTH_SHORT).show()
                        showSettingsDialog()
                    }
                    10 -> {
                        AlertDialog.Builder(this)
                            .setTitle("投影仪缓存存储说明")
                            .setMessage(
                                "1. 视频播放缓冲：全部在投影仪内存（RAM）中动态流式缓冲，退出播放即自动释放，不会把电影写入闪存占满空间。\n\n" +
                                "2. 封面图片缓存：保存在应用专属缓存目录（${cacheDir.absolutePath}），上限约 40MB 自动淘汰，可随时点击「清理缓存」清空。\n\n" +
                                "3. 历史记录与收藏：仅占几 KB 文本，保存在本机应用配置中。"
                            )
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showFontScaleDialog() {
        val options = arrayOf(
            "标准 (1.0x) — 手机/近距离观看",
            "大号 (1.25x) — 投影仪推荐（默认）",
            "特大 (1.45x) — 远距离客厅大屏",
            "超大 (1.65x) — 极清大字模式"
        )
        val values = floatArrayOf(1.0f, 1.25f, 1.45f, 1.65f)
        val cur = LocalStore.getFontScale(this)
        val checked = values.indices.minByOrNull { kotlin.math.abs(values[it] - cur) } ?: 1
        AlertDialog.Builder(this)
            .setTitle("选择全局字体大小")
            .setSingleChoiceItems(options, checked) { dialog, which ->
                LocalStore.saveFontScale(this, values[which])
                dialog.dismiss()
                Toast.makeText(this, "字体大小已切换，立即刷新界面", Toast.LENGTH_SHORT).show()
                recreate()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSourcesManageDialog() {
        val actions = arrayOf(
            "📶 一键测速全部点播源（查看实时信号）",
            "➕ 添加自定义点播源（MacCMS 接口）",
            "♻ 恢复默认 15 个高速点播源"
        )
        AlertDialog.Builder(this)
            .setTitle("点播源管理与测速（共 ${sources.size} 个）")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> runSourcesSignalProbe()
                    1 -> showAddSourceDialog()
                    2 -> {
                        sources = LocalStore.resetDefaultSources(this)
                        Toast.makeText(this, "已恢复默认 ${sources.size} 个点播源", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun runSourcesSignalProbe() {
        Toast.makeText(this, "正在并发测速全部 ${sources.size} 个点播源...", Toast.LENGTH_SHORT).show()
        progressBar.visibility = View.VISIBLE
        scope.launch {
            try {
                val map = LibreTvApi.probeSources(sources)
                val sorted = sources.sortedBy { s ->
                    val ms = map[s.key] ?: -1L
                    if (ms >= 0L) ms else Long.MAX_VALUE
                }
                val report = sorted.joinToString("\n") { s ->
                    val ms = map[s.key] ?: -1L
                    val sig = if (ms >= 0L) TvUi.formatSignal(ms) else "🔴 超时/不可用"
                    "${s.name}：$sig"
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("点播源实时信号排行")
                    .setMessage(report)
                    .setPositiveButton("按信号排序保存") { _, _ ->
                        sources = sorted
                        LocalStore.saveSources(this@MainActivity, sorted)
                        Toast.makeText(this@MainActivity, "已按最优信号排序保存", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun showAddSourceDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = TvUi.dp(this@MainActivity, 16)
            setPadding(p, p, p, 0)
        }
        val nameInput = EditText(this).apply {
            hint = "源名称（例如：测试资源）"
            setSingleLine(true)
        }
        val urlInput = EditText(this).apply {
            hint = "接口地址（例如：https://xxx/api.php/provide/vod）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        box.addView(nameInput)
        box.addView(urlInput)
        AlertDialog.Builder(this)
            .setTitle("添加自定义点播源")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val url = urlInput.text.toString().trim()
                if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                    sources = LocalStore.addCustomSource(this, nameInput.text.toString(), url)
                    Toast.makeText(this, "已添加源，当前共 ${sources.size} 个源", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "请输入以 http:// 或 https:// 开头的有效地址", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showServerUrlDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "例如 192.168.1.5:8080"
            setText(LocalStore.getServerUrl(this@MainActivity))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("修改电脑端服务器地址")
            .setView(input)
            .setPositiveButton("保存并重连") { _, _ ->
                val saved = LocalStore.saveServerUrl(this, input.text.toString())
                if (saved.isNotEmpty()) bootstrapAndLoad()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showSettingsDialog()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (currentTab != Tab.HOT) {
                onTabClicked(Tab.HOT)
                tabButtons[Tab.HOT]?.requestFocus()
                return true
            }
            val now = System.currentTimeMillis()
            if (now - lastBackPressedMs < 2000L) {
                finish()
            } else {
                lastBackPressedMs = now
                Toast.makeText(this, "再按一次返回键退出 LibreTV", Toast.LENGTH_SHORT).show()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ==================== 海报卡片适配器 ====================

    private class PosterAdapter(
        private val items: List<PosterCard>,
        private val onClick: (PosterCard) -> Unit
    ) : RecyclerView.Adapter<PosterAdapter.VH>() {

        class VH(
            val container: LinearLayout,
            val image: ImageView,
            val badge: TextView,
            val title: TextView,
            val subtitle: TextView
        ) : RecyclerView.ViewHolder(container)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val margin = TvUi.dp(ctx, 7)

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = TvUi.tvCardBg(ctx)
                setPadding(TvUi.dp(ctx, 6), TvUi.dp(ctx, 6), TvUi.dp(ctx, 6), TvUi.dp(ctx, 8))
                isFocusable = true
                isClickable = true
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(margin, margin, margin, margin) }
                TvUi.attachFocusScale(this, 1.05f)
            }

            val posterFrame = FrameLayout(ctx)
            val posterHeight = TvUi.dp(ctx, 185)
            val image = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#27272A"))
            }
            val badge = TextView(ctx).apply {
                textSize = TvUi.sp(ctx, 11f)
                setTextColor(Color.WHITE)
                background = TvUi.roundedBg(ctx, Color.parseColor("#CC1E3A8A"), radiusDp = 4)
                setPadding(TvUi.dp(ctx, 6), TvUi.dp(ctx, 2), TvUi.dp(ctx, 6), TvUi.dp(ctx, 2))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            posterFrame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, posterHeight))
            posterFrame.addView(badge, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = TvUi.dp(ctx, 6)
                marginEnd = TvUi.dp(ctx, 6)
            })

            val title = TextView(ctx).apply {
                setTextColor(TvUi.TEXT_PRIMARY)
                textSize = TvUi.sp(ctx, 14f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(TvUi.dp(ctx, 2), TvUi.dp(ctx, 6), TvUi.dp(ctx, 2), 0)
            }

            val subtitle = TextView(ctx).apply {
                setTextColor(TvUi.TEXT_SECONDARY)
                textSize = TvUi.sp(ctx, 11f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(TvUi.dp(ctx, 2), TvUi.dp(ctx, 2), TvUi.dp(ctx, 2), 0)
            }

            card.addView(posterFrame)
            card.addView(title)
            card.addView(subtitle)

            return VH(card, image, badge, title, subtitle)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.subtitle.text = item.subtitle
            holder.subtitle.visibility = if (item.subtitle.isBlank()) View.GONE else View.VISIBLE
            holder.badge.text = item.badgeTopRight
            holder.badge.visibility = if (item.badgeTopRight.isBlank()) View.GONE else View.VISIBLE

            TvUi.loadPoster(holder.image, item.cover)

            holder.container.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
