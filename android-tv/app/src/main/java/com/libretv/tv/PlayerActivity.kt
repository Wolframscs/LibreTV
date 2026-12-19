package com.libretv.tv

import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private var sourceKey: String = ""
    private var sourceName: String = ""
    private var sourceUrl: String = ""
    private var vodId: String = ""
    private var videoTitle: String = ""
    private var videoCover: String = ""
    private var videoRemarks: String = ""
    private var videoYear: String = ""
    private var episodes: List<String> = emptyList()
    private var currentEpisodeIndex: Int = 0
    private var pendingSeekMs: Long = 0L

    private var usedProxyForCurrent = false
    private var currentQualityText = "最高画质"
    private var currentSpeed = 1.0f
    private var currentResizeMode = 0
    private var lastBackPressedMs = 0L
    private var outroSkippedForEpisode = false

    private lateinit var playerView: PlayerView
    private lateinit var osdPanel: LinearLayout
    private lateinit var osdTitle: TextView
    private lateinit var osdMeta: TextView
    private lateinit var osdTime: TextView
    private lateinit var osdProgress: ProgressBar
    private lateinit var centerHint: TextView
    private lateinit var loadingSpinner: ProgressBar

    private var trackSelector: DefaultTrackSelector? = null
    private var player: ExoPlayer? = null

    private val hideOsdRunnable = Runnable { osdPanel.visibility = View.GONE }
    private val hideHintRunnable = Runnable { centerHint.visibility = View.GONE }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(0L)
                updateOsdProgress(pos, dur)

                // 每 5 秒落盘一次历史记录（只在播放超过 3 秒后）
                if (pos > 3000L && System.currentTimeMillis() - lastSavedMs > 5000L) {
                    saveWatchHistory(pos, dur)
                }

                // 自动跳过片尾
                val pref = LocalStore.getPlayerPrefs(this@PlayerActivity)
                if (!outroSkippedForEpisode && pref.skipOutroSec > 0 && dur > 60_000L) {
                    val triggerAt = dur - pref.skipOutroSec * 1000L
                    if (pos >= triggerAt && triggerAt > 10_000L) {
                        outroSkippedForEpisode = true
                        onEpisodeFinished()
                    }
                }
            }
            handler.postDelayed(this, 1000L)
        }
    }
    private var lastSavedMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        sourceKey = intent.getStringExtra("sourceKey") ?: ""
        sourceName = intent.getStringExtra("sourceName") ?: ""
        sourceUrl = intent.getStringExtra("sourceUrl") ?: ""
        vodId = intent.getStringExtra("vodId") ?: ""
        videoTitle = intent.getStringExtra("title") ?: "正在播放"
        videoCover = intent.getStringExtra("cover") ?: ""
        videoRemarks = intent.getStringExtra("remarks") ?: ""
        videoYear = intent.getStringExtra("year") ?: ""
        episodes = intent.getStringArrayListExtra("episodes") ?: emptyList()
        currentEpisodeIndex = intent.getIntExtra("episodeIndex", 0).coerceIn(0, (episodes.size - 1).coerceAtLeast(0))
        pendingSeekMs = intent.getLongExtra("startPositionMs", 0L)

        val pref = LocalStore.getPlayerPrefs(this)
        currentSpeed = pref.defaultSpeed
        currentResizeMode = pref.resizeMode

        setContentView(buildLayout())
        window.decorView.post { applyImmersiveFullscreen() }

        initPlayer()
        playEpisode(currentEpisodeIndex, pendingSeekMs)
        handler.post(tickRunnable)
    }

    private fun buildLayout(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        playerView = PlayerView(this).apply {
            useController = false // 使用自定义 TV 遥控器 OSD，体验更干净
            setBackgroundColor(Color.BLACK)
        }
        applyResizeMode(currentResizeMode)
        root.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        loadingSpinner = ProgressBar(this).apply {
            visibility = View.VISIBLE
        }
        root.addView(loadingSpinner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        centerHint = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            background = TvUi.roundedBg(this@PlayerActivity, Color.parseColor("#CC09090B"), radiusDp = 10)
            setPadding(TvUi.dp(this@PlayerActivity, 20), TvUi.dp(this@PlayerActivity, 10), TvUi.dp(this@PlayerActivity, 20), TvUi.dp(this@PlayerActivity, 10))
            visibility = View.GONE
        }
        root.addView(centerHint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        // 底部 TV OSD 信息条
        val pad = TvUi.dp(this, 24)
        osdPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#CC09090B"))
            setPadding(pad, TvUi.dp(this@PlayerActivity, 14), pad, TvUi.dp(this@PlayerActivity, 16))
            visibility = View.GONE
        }

        osdTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }

        osdMeta = TextView(this).apply {
            setTextColor(TvUi.TEXT_ACCENT)
            textSize = 13f
            setPadding(0, TvUi.dp(this@PlayerActivity, 4), 0, TvUi.dp(this@PlayerActivity, 8))
        }

        osdProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }

        osdTime = TextView(this).apply {
            setTextColor(TvUi.TEXT_SECONDARY)
            textSize = 12f
            setPadding(0, TvUi.dp(this@PlayerActivity, 6), 0, 0)
        }

        val tip = TextView(this).apply {
            text = "遥控器：OK 暂停/播放 · ←/→ 快退/快进 15s · ↑/↓ 或菜单键 切换清晰度/换源/选集/倍速"
            setTextColor(Color.parseColor("#71717A"))
            textSize = 11f
            setPadding(0, TvUi.dp(this@PlayerActivity, 4), 0, 0)
        }

        osdPanel.addView(osdTitle)
        osdPanel.addView(osdMeta)
        osdPanel.addView(osdProgress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            TvUi.dp(this, 6)
        ))
        osdPanel.addView(osdTime)
        osdPanel.addView(tip)

        root.addView(osdPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        // 触屏设备点击屏幕可显示/隐藏 OSD 或打开菜单
        playerView.setOnClickListener {
            if (osdPanel.visibility == View.VISIBLE) showPlayerMenu() else showOsd()
        }

        return root
    }

    private fun initPlayer() {
        // 默认强制选择最高可用码率/清晰度
        val selector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(true)
                .build()
        }
        trackSelector = selector

        val exo = ExoPlayer.Builder(this)
            .setTrackSelector(selector)
            .build()

        exo.playbackParameters = PlaybackParameters(currentSpeed)
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> loadingSpinner.visibility = View.VISIBLE
                    Player.STATE_READY -> {
                        loadingSpinner.visibility = View.GONE
                        if (pendingSeekMs > 0L) {
                            val target = pendingSeekMs
                            pendingSeekMs = 0L
                            exo.seekTo(target)
                            showCenterHint("已续播至 ${TvUi.formatDuration(target)}")
                        }
                    }
                    Player.STATE_ENDED -> {
                        loadingSpinner.visibility = View.GONE
                        onEpisodeFinished()
                    }
                    else -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val label = TvUi.formatQualityHeight(videoSize.height)
                if (label.isNotBlank()) {
                    currentQualityText = label
                    refreshOsdHeader()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                loadingSpinner.visibility = View.GONE
                val rawUrl = episodes.getOrNull(currentEpisodeIndex) ?: return
                if (!usedProxyForCurrent) {
                    // 直连失败自动改走电脑局域网代理 /api/proxy 兜底
                    usedProxyForCurrent = true
                    val resumeAt = exo.currentPosition.coerceAtLeast(0L)
                    pendingSeekMs = resumeAt
                    showCenterHint("直连失败，改用电脑代理重试...")
                    val proxied = LibreTvApi.proxyUrl(LocalStore.getServerUrl(this@PlayerActivity), rawUrl)
                    exo.setMediaItem(MediaItem.fromUri(proxied))
                    exo.prepare()
                    exo.playWhenReady = true
                } else {
                    showCenterHint("当前源播放失败，按 ↑/↓ 键换源")
                    Toast.makeText(this@PlayerActivity, "播放失败：${error.errorCodeName}，请按 ↑/↓ 键换源", Toast.LENGTH_LONG).show()
                }
            }
        })

        player = exo
        playerView.player = exo
    }

    private fun playEpisode(index: Int, startPositionMs: Long) {
        val rawUrl = episodes.getOrNull(index) ?: run {
            Toast.makeText(this, "无可用播放地址", Toast.LENGTH_SHORT).show()
            return
        }
        currentEpisodeIndex = index
        usedProxyForCurrent = false
        outroSkippedForEpisode = false
        currentQualityText = "最高画质"

        val pref = LocalStore.getPlayerPrefs(this)
        pendingSeekMs = if (startPositionMs > 3000L) {
            startPositionMs
        } else if (pref.skipIntroSec > 0) {
            pref.skipIntroSec * 1000L
        } else {
            0L
        }

        // 切集重置为默认最高清晰度
        trackSelector?.let { sel ->
            sel.parameters = sel.buildUponParameters()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setForceHighestSupportedBitrate(true)
                .build()
        }

        loadingSpinner.visibility = View.VISIBLE
        player?.apply {
            setMediaItem(MediaItem.fromUri(rawUrl))
            playbackParameters = PlaybackParameters(currentSpeed)
            prepare()
            playWhenReady = true
        }
        refreshOsdHeader()
        showOsd()
    }

    private fun onEpisodeFinished() {
        val pref = LocalStore.getPlayerPrefs(this)
        if (pref.autoPlayNext && currentEpisodeIndex + 1 < episodes.size) {
            showCenterHint("即将播放第 ${currentEpisodeIndex + 2} 集...")
            handler.postDelayed({
                if (!isFinishing) playEpisode(currentEpisodeIndex + 1, 0L)
            }, 1000L)
        } else {
            showCenterHint("已播放完毕")
        }
    }

    private fun refreshOsdHeader() {
        val epText = if (episodes.size > 1) " · 第 ${currentEpisodeIndex + 1}/${episodes.size} 集" else ""
        osdTitle.text = "$videoTitle$epText"
        val speedText = if (currentSpeed == 1.0f) "1.0x" else "${currentSpeed}x"
        val proxyText = if (usedProxyForCurrent) " · 代理通道" else ""
        osdMeta.text = "源：$sourceName$proxyText  ·  画质：$currentQualityText  ·  倍速：$speedText"
    }

    private fun updateOsdProgress(pos: Long, dur: Long) {
        osdTime.text = "${TvUi.formatDuration(pos)} / ${TvUi.formatDuration(dur)}"
        if (dur > 0L) {
            osdProgress.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
        }
    }

    private fun showOsd() {
        refreshOsdHeader()
        osdPanel.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsdRunnable)
        handler.postDelayed(hideOsdRunnable, 4500L)
    }

    private fun showCenterHint(text: String) {
        centerHint.text = text
        centerHint.visibility = View.VISIBLE
        handler.removeCallbacks(hideHintRunnable)
        handler.postDelayed(hideHintRunnable, 2200L)
    }

    private fun saveWatchHistory(pos: Long, dur: Long) {
        if (vodId.isBlank() || sourceKey.isBlank()) return
        lastSavedMs = System.currentTimeMillis()
        LocalStore.upsertHistory(
            this,
            HistoryItem(
                sourceKey = sourceKey,
                sourceName = sourceName,
                sourceUrl = sourceUrl,
                vodId = vodId,
                title = videoTitle,
                pic = videoCover,
                episodeIndex = currentEpisodeIndex,
                totalEpisodes = episodes.size,
                positionMs = pos,
                durationMs = dur,
                updatedAt = lastSavedMs
            )
        )
    }

    private fun applyResizeMode(mode: Int) {
        currentResizeMode = mode
        playerView.resizeMode = when (mode) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    // ==================== 播放内原生 TV 菜单 ====================

    private fun showPlayerMenu() {
        val isFav = LocalStore.isFavorite(this, sourceKey, vodId)
        val resizeLabel = when (currentResizeMode) {
            1 -> "铺满裁切"
            2 -> "拉伸填充"
            else -> "自适应原比例"
        }
        val epText = if (episodes.size > 1) "第 ${currentEpisodeIndex + 1}/${episodes.size} 集" else "单集"

        val items = arrayOf(
            "🎞 切换清晰度（当前：$currentQualityText）",
            "🔄 切换播放源（当前：$sourceName）",
            "📋 选集（$epText）",
            "⏩ 倍速播放（当前：${currentSpeed}x）",
            "🖥 画面比例（当前：$resizeLabel）",
            if (isFav) "★ 取消收藏" else "⭐ 加入收藏"
        )

        AlertDialog.Builder(this)
            .setTitle("播放控制")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showQualityDialog()
                    1 -> showSwitchSourceDialog()
                    2 -> showEpisodeDialog()
                    3 -> showSpeedDialog()
                    4 -> showResizeDialog()
                    5 -> {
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
                        showCenterHint(if (added) "已加入收藏" else "已取消收藏")
                    }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showQualityDialog() {
        val exo = player ?: return
        val selector = trackSelector ?: return

        data class VideoTrackChoice(
            val label: String,
            val height: Int,
            val bitrate: Int,
            val group: androidx.media3.common.TrackGroup,
            val trackIndex: Int,
            val selected: Boolean
        )

        val choices = mutableListOf<VideoTrackChoice>()
        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val q = TvUi.formatQualityHeight(fmt.height).ifBlank { "${fmt.width}×${fmt.height}" }
                val br = if (fmt.bitrate > 0) " (${String.format("%.1fM", fmt.bitrate / 1_000_000f)})" else ""
                choices.add(
                    VideoTrackChoice(
                        label = "$q$br",
                        height = fmt.height,
                        bitrate = fmt.bitrate,
                        group = group.mediaTrackGroup,
                        trackIndex = i,
                        selected = group.isTrackSelected(i)
                    )
                )
            }
        }

        if (choices.size <= 1) {
            AlertDialog.Builder(this)
                .setTitle("清晰度选择")
                .setMessage("当前源仅提供单一清晰度（$currentQualityText）。\n如需更高画质，可直接切换其他播放源。")
                .setPositiveButton("去换源") { _, _ -> showSwitchSourceDialog() }
                .setNegativeButton("关闭", null)
                .show()
            return
        }

        val sorted = choices.sortedWith(compareByDescending<VideoTrackChoice> { it.height }.thenByDescending { it.bitrate })
        val labels = (listOf("自动（默认最高画质）") + sorted.map {
            if (it.selected) "${it.label}  ✓" else it.label
        }).toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("切换清晰度")
            .setItems(labels) { _, which ->
                if (which == 0) {
                    selector.parameters = selector.buildUponParameters()
                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                        .setForceHighestSupportedBitrate(true)
                        .build()
                    showCenterHint("已切回自动最高画质")
                } else {
                    val picked = sorted[which - 1]
                    selector.parameters = selector.buildUponParameters()
                        .setForceHighestSupportedBitrate(false)
                        .setOverrideForType(TrackSelectionOverride(picked.group, picked.trackIndex))
                        .build()
                    currentQualityText = TvUi.formatQualityHeight(picked.height).ifBlank { picked.label }
                    refreshOsdHeader()
                    showCenterHint("已切换清晰度：${picked.label}")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSwitchSourceDialog() {
        showCenterHint("正在搜索其他可用源...")
        scope.launch {
            try {
                val server = LocalStore.getServerUrl(this@PlayerActivity)
                val allSources = LocalStore.getSources(this@PlayerActivity).ifEmpty {
                    LibreTvApi.fetchSources(server).also { LocalStore.saveSources(this@PlayerActivity, it) }
                }
                val hits = LibreTvApi.search(server, videoTitle, allSources)
                val trimmed = videoTitle.trim()
                val matched = hits.filter {
                    it.name.trim() == trimmed || it.name.trim().startsWith(trimmed)
                }.ifEmpty { hits }

                if (matched.isEmpty()) {
                    Toast.makeText(this@PlayerActivity, "未找到其他同名资源", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val labels = matched.map { item ->
                    val tag = if (item.sourceKey == sourceKey && item.vodId == vodId) " [当前]" else ""
                    val info = listOf(item.remarks, item.year).filter { it.isNotBlank() }.joinToString(" · ")
                    "${item.sourceName}$tag  ${if (info.isNotBlank()) "($info)" else ""}"
                }.toTypedArray()

                AlertDialog.Builder(this@PlayerActivity)
                    .setTitle("切换播放源")
                    .setItems(labels) { _, which ->
                        val picked = matched[which]
                        switchToCandidate(picked, allSources)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@PlayerActivity, "换源搜索失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun switchToCandidate(picked: SearchResultItem, allSources: List<SourceConfig>) {
        val currentPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        showCenterHint("正在切换到 ${picked.sourceName}...")
        scope.launch {
            try {
                val server = LocalStore.getServerUrl(this@PlayerActivity)
                val url = picked.sourceUrl.ifBlank {
                    allSources.firstOrNull { it.key == picked.sourceKey }?.url ?: ""
                }
                val detail = LibreTvApi.fetchDetail(
                    server,
                    picked.vodId,
                    SourceConfig(key = picked.sourceKey, name = picked.sourceName, url = url)
                )
                if (detail.episodes.isEmpty()) {
                    Toast.makeText(this@PlayerActivity, "该源暂无可播放地址", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                sourceKey = picked.sourceKey
                sourceName = picked.sourceName
                sourceUrl = url
                vodId = picked.vodId
                episodes = detail.episodes
                val targetIdx = currentEpisodeIndex.coerceIn(0, episodes.lastIndex)
                playEpisode(targetIdx, currentPos)
            } catch (e: Exception) {
                Toast.makeText(this@PlayerActivity, "切换源失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showEpisodeDialog() {
        if (episodes.size <= 1) {
            Toast.makeText(this, "当前影片只有 1 集", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = episodes.indices.map { idx ->
            if (idx == currentEpisodeIndex) "第 ${idx + 1} 集  (正在播放)" else "第 ${idx + 1} 集"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择剧集")
            .setItems(labels) { _, which -> playEpisode(which, 0L) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSpeedDialog() {
        val labels = arrayOf("0.75x", "1.0x（正常）", "1.25x", "1.5x", "2.0x")
        val values = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        AlertDialog.Builder(this)
            .setTitle("倍速播放")
            .setItems(labels) { _, i ->
                currentSpeed = values[i]
                player?.playbackParameters = PlaybackParameters(currentSpeed)
                val pref = LocalStore.getPlayerPrefs(this)
                LocalStore.savePlayerPrefs(this, pref.copy(defaultSpeed = currentSpeed))
                refreshOsdHeader()
                showCenterHint("倍速：${currentSpeed}x")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showResizeDialog() {
        val labels = arrayOf("自适应原比例（推荐）", "铺满全屏（智能裁切）", "拉伸填满画面")
        AlertDialog.Builder(this)
            .setTitle("画面比例")
            .setItems(labels) { _, i ->
                applyResizeMode(i)
                val pref = LocalStore.getPlayerPrefs(this)
                LocalStore.savePlayerPrefs(this, pref.copy(resizeMode = i))
                showCenterHint("画面比例：${labels[i]}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 遥控器按键处理 ====================

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val exo = player
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (exo != null) {
                    if (exo.isPlaying) {
                        exo.pause()
                        showCenterHint("已暂停")
                    } else {
                        exo.play()
                        showCenterHint("继续播放")
                    }
                    showOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (exo != null) {
                    val next = (exo.currentPosition - 15_000L).coerceAtLeast(0L)
                    exo.seekTo(next)
                    showCenterHint("快退 15s · ${TvUi.formatDuration(next)}")
                    showOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (exo != null) {
                    val dur = exo.duration.coerceAtLeast(0L)
                    val next = (exo.currentPosition + 15_000L).let { if (dur > 0L) it.coerceAtMost(dur) else it }
                    exo.seekTo(next)
                    showCenterHint("快进 15s · ${TvUi.formatDuration(next)}")
                    showOsd()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS -> {
                showPlayerMenu()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (osdPanel.visibility == View.VISIBLE) {
                    osdPanel.visibility = View.GONE
                    return true
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedMs < 2000L) {
                    finish()
                } else {
                    lastBackPressedMs = now
                    showCenterHint("再按一次返回键退出播放")
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        super.onPause()
        player?.let { p ->
            saveWatchHistory(p.currentPosition.coerceAtLeast(0L), p.duration.coerceAtLeast(0L))
            p.pause()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        player?.let { p ->
            saveWatchHistory(p.currentPosition.coerceAtLeast(0L), p.duration.coerceAtLeast(0L))
            p.release()
        }
        player = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { c ->
                    c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                    )
            }
        }
    }
}
