package com.libretv.tv

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DetailActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var sourceKey: String = ""
    private var sourceName: String = ""
    private var sourceUrl: String = ""
    private var vodId: String = ""
    private var videoTitle: String = ""
    private var videoCover: String = ""
    private var videoRemarks: String = ""
    private var videoYear: String = ""

    private var episodes: List<String> = emptyList()
    private var reversed: Boolean = false
    private var lastEpisodeIndex: Int = 0
    private var lastPositionMs: Long = 0L

    private lateinit var posterImage: ImageView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var descView: TextView
    private lateinit var playBtn: Button
    private lateinit var favBtn: Button
    private lateinit var switchSourceBtn: Button
    private lateinit var reverseBtn: Button
    private lateinit var epCountView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var episodeRecycler: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sourceKey = intent.getStringExtra("sourceKey") ?: ""
        sourceName = intent.getStringExtra("sourceName") ?: ""
        sourceUrl = intent.getStringExtra("sourceUrl") ?: ""
        vodId = intent.getStringExtra("vodId") ?: ""
        videoTitle = intent.getStringExtra("title") ?: "未知影片"
        videoCover = intent.getStringExtra("cover") ?: ""
        videoRemarks = intent.getStringExtra("remarks") ?: ""
        videoYear = intent.getStringExtra("year") ?: ""

        setContentView(buildLayout())
        refreshHistoryAndFavUi()
        loadDetail()
    }

    override fun onResume() {
        super.onResume()
        refreshHistoryAndFavUi()
        bindEpisodes()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildLayout(): View {
        val pad = TvUi.dp(this, 24)
        val gap = TvUi.dp(this, 12)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(TvUi.BG_ROOT)
            setPadding(pad, TvUi.dp(this@DetailActivity, 18), pad, TvUi.dp(this@DetailActivity, 16))
        }

        // 上半部：海报 + 影片信息 + 操作按钮
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        posterImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#27272A"))
        }
        headerRow.addView(posterImage, LinearLayout.LayoutParams(
            TvUi.dp(this, 140),
            TvUi.dp(this, 196)
        ).apply { marginEnd = TvUi.dp(this@DetailActivity, 20) })

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        titleView = TextView(this).apply {
            text = videoTitle
            setTextColor(TvUi.TEXT_PRIMARY)
            textSize = TvUi.sp(this@DetailActivity, 22f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

        metaView = TextView(this).apply {
            setTextColor(TvUi.TEXT_ACCENT)
            textSize = TvUi.sp(this@DetailActivity, 13f)
            setPadding(0, TvUi.dp(this@DetailActivity, 6), 0, TvUi.dp(this@DetailActivity, 8))
        }

        descView = TextView(this).apply {
            setTextColor(TvUi.TEXT_SECONDARY)
            textSize = TvUi.sp(this@DetailActivity, 13f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, TvUi.dp(this@DetailActivity, 14), 0, 0)
        }

        playBtn = makeButton("▶ 立即播放", primary = true) {
            if (episodes.isEmpty()) {
                Toast.makeText(this, "暂无可播放剧集，请尝试切换播放源", Toast.LENGTH_SHORT).show()
            } else {
                val idx = lastEpisodeIndex.coerceIn(0, episodes.lastIndex)
                launchPlayer(idx, lastPositionMs)
            }
        }
        favBtn = makeButton("⭐ 收藏", primary = false) { toggleFavorite() }
        switchSourceBtn = makeButton("🔄 换源", primary = false) { showSwitchSourceDialog() }
        reverseBtn = makeButton("⇅ 倒序", primary = false) {
            reversed = !reversed
            reverseBtn.text = if (reversed) "⇅ 正序" else "⇅ 倒序"
            bindEpisodes()
        }

        listOf(playBtn, favBtn, switchSourceBtn, reverseBtn).forEach { b ->
            btnRow.addView(b, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
        }

        infoCol.addView(titleView)
        infoCol.addView(metaView)
        infoCol.addView(descView)
        infoCol.addView(btnRow)

        headerRow.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(headerRow)

        // 剧集区标题 + 加载条
        val epHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@DetailActivity, 16), 0, TvUi.dp(this@DetailActivity, 8))
        }
        epCountView = TextView(this).apply {
            text = "剧集列表"
            setTextColor(TvUi.TEXT_PRIMARY)
            textSize = TvUi.sp(this@DetailActivity, 16f)
            setTypeface(null, Typeface.BOLD)
        }
        progressBar = ProgressBar(this).apply {
            visibility = View.VISIBLE
        }
        epHeader.addView(epCountView)
        epHeader.addView(progressBar, LinearLayout.LayoutParams(
            TvUi.dp(this, 22),
            TvUi.dp(this, 22)
        ).apply { marginStart = gap })
        root.addView(epHeader)

        val fontScale = LocalStore.getFontScale(this)
        val span = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            if (fontScale >= 1.45f) 6 else 8
        } else {
            if (fontScale >= 1.45f) 3 else 4
        }
        episodeRecycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@DetailActivity, span)
            clipToPadding = false
            setPadding(0, TvUi.dp(this@DetailActivity, 4), 0, TvUi.dp(this@DetailActivity, 20))
        }
        root.addView(episodeRecycler, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        playBtn.requestFocus()
        return root
    }

    private fun makeButton(label: String, primary: Boolean, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = TvUi.sp(this@DetailActivity, 14f)
            setTextColor(TvUi.TEXT_PRIMARY)
            background = TvUi.tvButtonBg(this@DetailActivity, primary = primary)
            setPadding(TvUi.dp(this@DetailActivity, 16), TvUi.dp(this@DetailActivity, 9), TvUi.dp(this@DetailActivity, 16), TvUi.dp(this@DetailActivity, 9))
            minHeight = 0
            minimumHeight = 0
            isFocusable = true
            TvUi.attachFocusScale(this, 1.06f)
            setOnClickListener { onClick() }
        }
    }

    private fun refreshHistoryAndFavUi() {
        val h = LocalStore.findHistory(this, sourceKey, vodId)
        if (h != null) {
            lastEpisodeIndex = h.episodeIndex
            lastPositionMs = h.positionMs
            val epLabel = if (episodes.size > 1 || h.totalEpisodes > 1) "第${h.episodeIndex + 1}集 " else ""
            playBtn.text = "▶ 继续播放 $epLabel${TvUi.formatDuration(h.positionMs)}"
        } else {
            lastEpisodeIndex = 0
            lastPositionMs = 0L
            playBtn.text = "▶ 立即播放"
        }

        val isFav = LocalStore.isFavorite(this, sourceKey, vodId)
        favBtn.text = if (isFav) "★ 已收藏" else "⭐ 收藏"
        favBtn.background = TvUi.tvButtonBg(this, active = isFav)

        if (videoCover.isNotBlank()) {
            TvUi.loadPoster(posterImage, LibreTvApi.proxyUrl(this, videoCover))
        }
        metaView.text = listOf(sourceName, videoYear, videoRemarks).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun toggleFavorite() {
        val added = LocalStore.toggleFavorite(
            this,
            FavoriteItem(
                sourceKey = sourceKey,
                sourceName = sourceName,
                sourceUrl = sourceUrl,
                vodId = vodId,
                title = videoTitle,
                pic = videoCover,
                remarks = videoRemarks,
                year = videoYear,
                addedAt = System.currentTimeMillis()
            )
        )
        refreshHistoryAndFavUi()
        Toast.makeText(this, if (added) "已加入收藏" else "已取消收藏", Toast.LENGTH_SHORT).show()
    }

    private fun loadDetail() {
        progressBar.visibility = View.VISIBLE
        epCountView.text = "正在加载剧集..."
        scope.launch {
            try {
                val resolvedUrl = sourceUrl.ifBlank {
                    LocalStore.getSources(this@DetailActivity).firstOrNull { it.key == sourceKey }?.url ?: ""
                }
                if (resolvedUrl.isBlank()) throw IllegalStateException("未找到该点播源地址")
                sourceUrl = resolvedUrl

                val detail = LibreTvApi.fetchDetail(
                    this@DetailActivity,
                    vodId,
                    SourceConfig(key = sourceKey, name = sourceName, url = resolvedUrl)
                )
                episodes = detail.episodes
                val info = detail.videoInfo
                if (info.title.isNotBlank()) {
                    videoTitle = info.title
                    titleView.text = videoTitle
                }
                if (info.cover.isNotBlank()) {
                    videoCover = info.cover
                    TvUi.loadPoster(posterImage, LibreTvApi.proxyUrl(this@DetailActivity, videoCover))
                }
                if (info.year.isNotBlank()) videoYear = info.year
                if (info.remarks.isNotBlank()) videoRemarks = info.remarks
                metaView.text = listOf(sourceName, info.year, info.area, info.typeName, info.remarks)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                descView.text = info.desc.ifBlank { "暂无简介" }

                epCountView.text = "剧集列表（共 ${episodes.size} 集）"
                refreshHistoryAndFavUi()
                bindEpisodes()
            } catch (e: Exception) {
                epCountView.text = "加载失败：${e.message}（可点击「换源」重试）"
                Toast.makeText(this@DetailActivity, "获取详情失败：${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun bindEpisodes() {
        val indices = if (reversed) episodes.indices.reversed().toList() else episodes.indices.toList()
        episodeRecycler.adapter = object : RecyclerView.Adapter<EpisodeVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpisodeVH {
                val ctx = parent.context
                val m = TvUi.dp(ctx, 4)
                val btn = Button(ctx).apply {
                    isAllCaps = false
                    textSize = TvUi.sp(ctx, 13f)
                    setTextColor(TvUi.TEXT_PRIMARY)
                    minHeight = TvUi.dp(ctx, 40)
                    minimumHeight = TvUi.dp(ctx, 40)
                    isFocusable = true
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(m, m, m, m) }
                    TvUi.attachFocusScale(this, 1.06f)
                }
                return EpisodeVH(btn)
            }

            override fun onBindViewHolder(holder: EpisodeVH, position: Int) {
                val realIdx = indices[position]
                val isCurrent = realIdx == lastEpisodeIndex && episodes.isNotEmpty()
                holder.btn.text = if (episodes.size == 1) "正片" else "第 ${realIdx + 1} 集"
                holder.btn.background = TvUi.tvButtonBg(this@DetailActivity, active = isCurrent)
                holder.btn.setOnClickListener {
                    val resumePos = if (realIdx == lastEpisodeIndex) lastPositionMs else 0L
                    launchPlayer(realIdx, resumePos)
                }
            }

            override fun getItemCount(): Int = indices.size
        }
    }

    private class EpisodeVH(val btn: Button) : RecyclerView.ViewHolder(btn)

    private fun showSwitchSourceDialog() {
        Toast.makeText(this, "正在搜索其他可用源...", Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val allSources = LocalStore.getSources(this@DetailActivity).ifEmpty {
                    LibreTvApi.fetchSources(this@DetailActivity).also { LocalStore.saveSources(this@DetailActivity, it) }
                }
                val hits = LibreTvApi.search(this@DetailActivity, videoTitle, allSources)
                val trimmed = videoTitle.trim()
                val matched = hits.filter {
                    it.name.trim() == trimmed || it.name.trim().startsWith(trimmed)
                }.ifEmpty { hits }

                if (matched.isEmpty()) {
                    Toast.makeText(this@DetailActivity, "其他源暂未找到同名资源", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val labels = matched.map { item ->
                    val currentTag = if (item.sourceKey == sourceKey && item.vodId == vodId) " [当前]" else ""
                    val sig = TvUi.formatSignal(item.latencyMs)
                    val sigPart = if (sig.isNotBlank()) "  $sig" else ""
                    val info = listOf(item.remarks, item.year).filter { it.isNotBlank() }.joinToString(" · ")
                    "${item.sourceName}$currentTag$sigPart${if (info.isNotBlank()) "  ($info)" else ""}"
                }.toTypedArray()

                AlertDialog.Builder(this@DetailActivity)
                    .setTitle("切换播放源（按信号从优到劣 · 共 ${matched.size} 个）")
                    .setItems(labels) { _, which ->
                        val picked = matched[which]
                        sourceKey = picked.sourceKey
                        sourceName = picked.sourceName
                        sourceUrl = picked.sourceUrl.ifBlank {
                            allSources.firstOrNull { it.key == picked.sourceKey }?.url ?: ""
                        }
                        vodId = picked.vodId
                        if (picked.pic.isNotBlank()) videoCover = picked.pic
                        episodes = emptyList()
                        refreshHistoryAndFavUi()
                        loadDetail()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@DetailActivity, "搜索换源失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun launchPlayer(episodeIndex: Int, startPositionMs: Long) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra("sourceKey", sourceKey)
            putExtra("sourceName", sourceName)
            putExtra("sourceUrl", sourceUrl)
            putExtra("vodId", vodId)
            putExtra("title", videoTitle)
            putExtra("cover", videoCover)
            putExtra("remarks", videoRemarks)
            putExtra("year", videoYear)
            putExtra("episodeIndex", episodeIndex)
            putExtra("startPositionMs", startPositionMs)
            putStringArrayListExtra("episodes", ArrayList(episodes))
        }
        startActivity(intent)
    }
}
