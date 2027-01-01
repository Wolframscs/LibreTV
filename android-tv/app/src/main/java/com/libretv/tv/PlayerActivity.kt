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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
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

@OptIn(markerClass = [UnstableApi::class])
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
    private var isUserSeeking = false
    private var bufferingStartMs = 0L
    private var isAutoSwitching = false
    private val failedSourceKeys = HashSet<String>()

    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var osdPanel: LinearLayout
    private lateinit var osdTitle: TextView
    private lateinit var osdMeta: TextView
    private lateinit var osdTime: TextView
    private lateinit var osdSeekBar: SeekBar
    private lateinit var controlBar: LinearLayout
    private lateinit var btnPlayPause: Button
    private lateinit var btnPrevEp: Button
    private lateinit var btnNextEp: Button
    private lateinit var btnRewind: Button
    private lateinit var btnForward: Button
    private lateinit var btnQuality: Button
    private lateinit var btnSpeed: Button
    private lateinit var btnSource: Button
    private lateinit var btnEpisodes: Button
    private lateinit var btnResize: Button
    private lateinit var btnFav: Button
    private lateinit var centerHint: TextView
    private lateinit var loadingSpinner: ProgressBar

    private var trackSelector: DefaultTrackSelector? = null
    private var player: ExoPlayer? = null

    private val speedCycle = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
    private val hideOsdRunnable = Runnable { hideOsd() }
    private val hideHintRunnable = Runnable { centerHint.visibility = View.GONE }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(0L)
                if (!isUserSeeking) {
                    updateOsdProgress(pos, dur)
                }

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

                // 连续卡顿缓冲超过 12 秒时，自动切换信号最好的可用源
                if (pref.autoSwitchBestSource &&
                    !isAutoSwitching &&
                    bufferingStartMs > 0L &&
                    p.playbackState == Player.STATE_BUFFERING &&
                    System.currentTimeMillis() - bufferingStartMs >= 12_000L
                ) {
                    bufferingStartMs = 0L
                    autoSwitchToBestSource("当前源缓冲卡顿")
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
            useController = false // 使用自定义 TV + 触控一体化 OSD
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
            textSize = TvUi.sp(this@PlayerActivity, 18f)
            setTypeface(null, Typeface.BOLD)
            background = TvUi.roundedBg(this@PlayerActivity, Color.parseColor("#CC09090B"), radiusDp = 10)
            setPadding(
                TvUi.dp(this@PlayerActivity, 20),
                TvUi.dp(this@PlayerActivity, 10),
                TvUi.dp(this@PlayerActivity, 20),
                TvUi.dp(this@PlayerActivity, 10)
            )
            visibility = View.GONE
        }
        root.addView(centerHint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        // 顶部快捷条（方便手机/电脑鼠标点击返回或打开菜单；不抢占遥控器焦点）
        val pad = TvUi.dp(this, 22)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#9909090B"))
            setPadding(pad, TvUi.dp(this@PlayerActivity, 10), pad, TvUi.dp(this@PlayerActivity, 10))
            visibility = View.GONE
        }
        val backBtn = makeOsdButton("← 返回", focusable = false) { finish() }
        val spacer = View(this)
        val menuBtn = makeOsdButton("⚙ 菜单", focusable = false) { showPlayerMenu() }
        topBar.addView(backBtn)
        topBar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(menuBtn)
        root.addView(topBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // 底部 TV + 触控一体化 OSD 面板
        osdPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#D909090B"))
            setPadding(pad, TvUi.dp(this@PlayerActivity, 12), pad, TvUi.dp(this@PlayerActivity, 14))
            visibility = View.GONE
        }

        // 标题 + 状态信息
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        osdTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = TvUi.sp(this@PlayerActivity, 17f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
        }
        osdMeta = TextView(this).apply {
            setTextColor(TvUi.TEXT_ACCENT)
            textSize = TvUi.sp(this@PlayerActivity, 12f)
            gravity = Gravity.END
            setPadding(TvUi.dp(this@PlayerActivity, 12), 0, 0, 0)
        }
        headerRow.addView(osdTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(osdMeta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 可拖动进度条 + 时间显示
        val progressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@PlayerActivity, 6), 0, TvUi.dp(this@PlayerActivity, 6))
        }
        osdSeekBar = SeekBar(this).apply {
            max = 1000
            progress = 0
            isFocusable = false // 遥控器用方向键快进/导航按钮，避免焦点卡在进度条上；触控/鼠标可直接拖动
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = player?.duration?.coerceAtLeast(0L) ?: 0L
                        if (dur > 0L) {
                            val previewPos = (dur * progress) / 1000L
                            osdTime.text = "${TvUi.formatDuration(previewPos)} / ${TvUi.formatDuration(dur)}"
                        }
                        resetOsdAutoHide()
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = true
                    handler.removeCallbacks(hideOsdRunnable)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = false
                    val exo = player
                    val dur = exo?.duration?.coerceAtLeast(0L) ?: 0L
                    if (exo != null && dur > 0L && seekBar != null) {
                        val target = (dur * seekBar.progress) / 1000L
                        exo.seekTo(target)
                        showCenterHint("跳转至 ${TvUi.formatDuration(target)}")
                    }
                    resetOsdAutoHide()
                }
            })
        }
        osdTime = TextView(this).apply {
            setTextColor(TvUi.TEXT_SECONDARY)
            textSize = TvUi.sp(this@PlayerActivity, 12f)
            setPadding(TvUi.dp(this@PlayerActivity, 10), 0, 0, 0)
        }
        progressRow.addView(osdSeekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        progressRow.addView(osdTime, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 左下角快捷控制栏（无需进菜单，直接调节下一集、快进/快退、清晰度、倍速、换源、选集、比例、收藏）
        val btnGap = TvUi.dp(this, 8)
        controlBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(0, TvUi.dp(this@PlayerActivity, 4), 0, TvUi.dp(this@PlayerActivity, 2))
        }

        btnPlayPause = makeOsdButton("⏸ 暂停", primary = true) {
            togglePlayPause()
            resetOsdAutoHide()
        }
        btnPrevEp = makeOsdButton("⏮ 上一集") {
            playPrevEpisode()
        }
        btnNextEp = makeOsdButton("⏭ 下一集") {
            playNextEpisode()
        }
        btnRewind = makeOsdButton("⏪ -15s") {
            seekBy(-15_000L, keepControlFocus = true)
        }
        btnForward = makeOsdButton("⏩ +15s") {
            seekBy(15_000L, keepControlFocus = true)
        }
        btnQuality = makeOsdButton("🎞 $currentQualityText") {
            resetOsdAutoHide()
            showQualityDialog()
        }
        btnSpeed = makeOsdButton("⚡ ${currentSpeed}x") {
            cycleSpeed()
            resetOsdAutoHide()
        }.apply {
            setOnLongClickListener {
                showSpeedDialog()
                true
            }
        }
        btnSource = makeOsdButton("🔄 换源") {
            resetOsdAutoHide()
            showSwitchSourceDialog()
        }
        btnEpisodes = makeOsdButton("📋 选集") {
            resetOsdAutoHide()
            showEpisodeDialog()
        }
        btnResize = makeOsdButton("🖥 原比例") {
            cycleResizeMode()
            resetOsdAutoHide()
        }
        btnFav = makeOsdButton("⭐ 收藏") {
            toggleFavorite()
            resetOsdAutoHide()
        }

        val controls = listOf(
            btnPlayPause,
            btnPrevEp,
            btnNextEp,
            btnRewind,
            btnForward,
            btnQuality,
            btnSpeed,
            btnSource,
            btnEpisodes,
            btnResize,
            btnFav
        )
        controls.forEach { btn ->
            controlBar.addView(btn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = btnGap })
        }

        val controlScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            addView(controlBar)
        }

        val tip = TextView(this).apply {
            text = "遥控器：←/→ 快退/快进15s · ↑/↓ 呼出底部快捷栏（直接切下一集/清晰度/倍速/换源） · OK 确认/暂停"
            setTextColor(Color.parseColor("#71717A"))
            textSize = TvUi.sp(this@PlayerActivity, 11f)
            setPadding(0, TvUi.dp(this@PlayerActivity, 5), 0, 0)
        }

        osdPanel.addView(headerRow)
        osdPanel.addView(progressRow)
        osdPanel.addView(controlScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        osdPanel.addView(tip)

        root.addView(osdPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        // 触屏或鼠标点击画面：显示/隐藏底部快捷控制栏
        playerView.setOnClickListener {
            if (osdPanel.visibility == View.VISIBLE) hideOsd() else showOsd(focusControls = false)
        }

        refreshControlBarState()
        return root
    }

    private fun makeOsdButton(
        label: String,
        primary: Boolean = false,
        focusable: Boolean = true,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = TvUi.sp(this@PlayerActivity, 13f)
            setTextColor(TvUi.TEXT_PRIMARY)
            background = TvUi.tvButtonBg(this@PlayerActivity, primary = primary)
            setPadding(
                TvUi.dp(this@PlayerActivity, 12),
                TvUi.dp(this@PlayerActivity, 6),
                TvUi.dp(this@PlayerActivity, 12),
                TvUi.dp(this@PlayerActivity, 6)
            )
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            isFocusable = focusable
            if (focusable) {
                TvUi.attachFocusScale(this, 1.06f)
            }
            setOnClickListener { onClick() }
        }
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
                    Player.STATE_BUFFERING -> {
                        loadingSpinner.visibility = View.VISIBLE
                        if (bufferingStartMs == 0L) bufferingStartMs = System.currentTimeMillis()
                    }
                    Player.STATE_READY -> {
                        loadingSpinner.visibility = View.GONE
                        bufferingStartMs = 0L
                        if (pendingSeekMs > 0L) {
                            val target = pendingSeekMs
                            pendingSeekMs = 0L
                            exo.seekTo(target)
                            showCenterHint("已续播至 ${TvUi.formatDuration(target)}")
                        }
                    }
                    Player.STATE_ENDED -> {
                        loadingSpinner.visibility = View.GONE
                        bufferingStartMs = 0L
                        onEpisodeFinished()
                    }
                    else -> Unit
                }
                refreshControlBarState()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshControlBarState()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val label = TvUi.formatQualityHeight(videoSize.height)
                if (label.isNotBlank()) {
                    currentQualityText = label
                    refreshOsdHeader()
                    refreshControlBarState()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                loadingSpinner.visibility = View.GONE
                bufferingStartMs = 0L
                val rawUrl = episodes.getOrNull(currentEpisodeIndex) ?: return
                if (!usedProxyForCurrent && !LocalStore.isStandaloneMode(this@PlayerActivity)) {
                    // 服务端模式下直连失败自动改走电脑局域网代理 /api/proxy 兜底
                    usedProxyForCurrent = true
                    val resumeAt = exo.currentPosition.coerceAtLeast(0L)
                    pendingSeekMs = resumeAt
                    showCenterHint("直连失败，改用电脑代理重试...")
                    val proxied = LibreTvApi.proxyUrl(this@PlayerActivity, rawUrl)
                    exo.setMediaItem(MediaItem.fromUri(proxied))
                    exo.prepare()
                    exo.playWhenReady = true
                } else if (LocalStore.getPlayerPrefs(this@PlayerActivity).autoSwitchBestSource && !isAutoSwitching) {
                    autoSwitchToBestSource("当前源播放异常")
                } else {
                    showCenterHint("当前源播放失败，按 ↓ 键点「换源」")
                    Toast.makeText(this@PlayerActivity, "播放失败：${error.errorCodeName}，请点击底部「换源」", Toast.LENGTH_LONG).show()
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
        refreshControlBarState()
        showOsd(focusControls = false)
    }

    private fun playNextEpisode() {
        if (episodes.size <= 1) {
            showCenterHint("当前影片只有 1 集")
            return
        }
        if (currentEpisodeIndex + 1 >= episodes.size) {
            showCenterHint("已经是最后一集了")
            return
        }
        val nextIdx = currentEpisodeIndex + 1
        showCenterHint("正在切换第 ${nextIdx + 1} 集...")
        playEpisode(nextIdx, 0L)
    }

    private fun playPrevEpisode() {
        if (episodes.size <= 1) {
            showCenterHint("当前影片只有 1 集")
            return
        }
        if (currentEpisodeIndex <= 0) {
            showCenterHint("已经是第一集了")
            return
        }
        val prevIdx = currentEpisodeIndex - 1
        showCenterHint("正在切换第 ${prevIdx + 1} 集...")
        playEpisode(prevIdx, 0L)
    }

    private fun togglePlayPause() {
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
            showCenterHint("已暂停")
        } else {
            exo.play()
            showCenterHint("继续播放")
        }
        refreshControlBarState()
    }

    private fun seekBy(deltaMs: Long, keepControlFocus: Boolean = false) {
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        val next = (exo.currentPosition + deltaMs).let { raw ->
            if (dur > 0L) raw.coerceIn(0L, dur) else raw.coerceAtLeast(0L)
        }
        exo.seekTo(next)
        val dirText = if (deltaMs >= 0L) "快进 ${deltaMs / 1000L}s" else "快退 ${-deltaMs / 1000L}s"
        showCenterHint("$dirText · ${TvUi.formatDuration(next)}")
        if (keepControlFocus) {
            resetOsdAutoHide()
        } else {
            showOsd(focusControls = false)
        }
    }

    private fun cycleSpeed() {
        val curIdx = speedCycle.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.01f }
        val nextSpeed = speedCycle[(curIdx + 1) % speedCycle.size]
        applySpeed(nextSpeed)
    }

    private fun applySpeed(speed: Float) {
        currentSpeed = speed
        player?.playbackParameters = PlaybackParameters(currentSpeed)
        val pref = LocalStore.getPlayerPrefs(this)
        LocalStore.savePlayerPrefs(this, pref.copy(defaultSpeed = currentSpeed))
        refreshOsdHeader()
        refreshControlBarState()
        showCenterHint("倍速：${currentSpeed}x")
    }

    private fun cycleResizeMode() {
        val next = (currentResizeMode + 1) % 3
        applyResizeMode(next)
        val pref = LocalStore.getPlayerPrefs(this)
        LocalStore.savePlayerPrefs(this, pref.copy(resizeMode = next))
        refreshControlBarState()
        val label = when (next) {
            1 -> "铺满全屏（裁切）"
            2 -> "拉伸填满"
            else -> "自适应原比例"
        }
        showCenterHint("画面比例：$label")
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
        refreshControlBarState()
        showCenterHint(if (added) "已加入收藏" else "已取消收藏")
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
        osdMeta.text = "源：$sourceName$proxyText · $currentQualityText · $speedText"
    }

    private fun refreshControlBarState() {
        if (!::btnPlayPause.isInitialized) return
        val playing = player?.isPlaying == true
        btnPlayPause.text = if (playing) "⏸ 暂停" else "▶ 播放"

        val multiEp = episodes.size > 1
        btnPrevEp.visibility = if (multiEp) View.VISIBLE else View.GONE
        btnNextEp.visibility = if (multiEp) View.VISIBLE else View.GONE
        btnEpisodes.visibility = if (multiEp) View.VISIBLE else View.GONE

        btnPrevEp.alpha = if (currentEpisodeIndex > 0) 1.0f else 0.45f
        btnNextEp.alpha = if (currentEpisodeIndex + 1 < episodes.size) 1.0f else 0.45f

        btnQuality.text = "🎞 $currentQualityText"
        btnSpeed.text = "⚡ ${currentSpeed}x"
        btnResize.text = when (currentResizeMode) {
            1 -> "🖥 铺满"
            2 -> "🖥 拉伸"
            else -> "🖥 原比例"
        }

        val isFav = LocalStore.isFavorite(this, sourceKey, vodId)
        btnFav.text = if (isFav) "★ 已收藏" else "⭐ 收藏"
        btnFav.background = TvUi.tvButtonBg(this, active = isFav)
    }

    private fun updateOsdProgress(pos: Long, dur: Long) {
        osdTime.text = "${TvUi.formatDuration(pos)} / ${TvUi.formatDuration(dur)}"
        if (dur > 0L) {
            osdSeekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
        }
    }

    private fun showOsd(focusControls: Boolean = false) {
        refreshOsdHeader()
        refreshControlBarState()
        osdPanel.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        if (focusControls) {
            controlBar.post {
                if (osdPanel.visibility == View.VISIBLE) {
                    val target = if (episodes.size > 1 && currentEpisodeIndex + 1 < episodes.size) {
                        btnNextEp
                    } else {
                        btnQuality
                    }
                    target.requestFocus()
                }
            }
        }
        resetOsdAutoHide()
    }

    private fun hideOsd() {
        handler.removeCallbacks(hideOsdRunnable)
        osdPanel.visibility = View.GONE
        topBar.visibility = View.GONE
        currentFocus?.clearFocus()
    }

    private fun resetOsdAutoHide() {
        handler.removeCallbacks(hideOsdRunnable)
        handler.postDelayed(hideOsdRunnable, 6000L)
    }

    private fun isControlBarFocused(): Boolean {
        return currentFocus?.parent === controlBar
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

    // ==================== 播放内完整菜单（按菜单键兜底） ====================

    private fun showPlayerMenu() {
        val isFav = LocalStore.isFavorite(this, sourceKey, vodId)
        val resizeLabel = when (currentResizeMode) {
            1 -> "铺满裁切"
            2 -> "拉伸填充"
            else -> "自适应原比例"
        }
        val epText = if (episodes.size > 1) "第 ${currentEpisodeIndex + 1}/${episodes.size} 集" else "单集"

        val items = arrayOf(
            "⏭ 下一集（$epText）",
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
                    0 -> playNextEpisode()
                    1 -> showQualityDialog()
                    2 -> showSwitchSourceDialog()
                    3 -> showEpisodeDialog()
                    4 -> showSpeedDialog()
                    5 -> showResizeDialog()
                    6 -> toggleFavorite()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private data class VideoTrackChoice(
        val label: String,
        val height: Int,
        val bitrate: Int,
        val group: androidx.media3.common.TrackGroup,
        val trackIndex: Int,
        val selected: Boolean
    )

    private fun showQualityDialog() {
        val exo = player ?: return
        val selector = trackSelector ?: return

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
                    refreshControlBarState()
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
                val allSources = LocalStore.getSources(this@PlayerActivity).ifEmpty {
                    LibreTvApi.fetchSources(this@PlayerActivity).also { LocalStore.saveSources(this@PlayerActivity, it) }
                }
                val hits = LibreTvApi.search(this@PlayerActivity, videoTitle, allSources)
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
                    val sig = TvUi.formatSignal(item.latencyMs)
                    val sigPart = if (sig.isNotBlank()) "  $sig" else ""
                    val info = listOf(item.remarks, item.year).filter { it.isNotBlank() }.joinToString(" · ")
                    "${item.sourceName}$tag$sigPart${if (info.isNotBlank()) "  ($info)" else ""}"
                }.toTypedArray()

                AlertDialog.Builder(this@PlayerActivity)
                    .setTitle("切换播放源（按信号从优到劣）")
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

    /** 播放失败或卡顿超时时，自动搜索并切换到信号最佳的备用源（保留当前播放进度） */
    private fun autoSwitchToBestSource(reason: String) {
        if (isAutoSwitching) return
        isAutoSwitching = true
        failedSourceKeys.add(sourceKey)
        showCenterHint("$reason，正在自动测速寻找最佳信号源...")

        scope.launch {
            try {
                val allSources = LocalStore.getSources(this@PlayerActivity).ifEmpty {
                    LibreTvApi.fetchSources(this@PlayerActivity).also { LocalStore.saveSources(this@PlayerActivity, it) }
                }
                val hits = LibreTvApi.search(this@PlayerActivity, videoTitle, allSources)
                val trimmed = videoTitle.trim()
                val candidates = hits
                    .filter { it.sourceKey !in failedSourceKeys }
                    .let { pool ->
                        pool.filter { it.name.trim() == trimmed || it.name.trim().startsWith(trimmed) }
                            .ifEmpty { pool }
                    }

                val best = candidates.firstOrNull()
                if (best == null) {
                    showCenterHint("暂无其他可用备用源，可按 ↓ 手动换源")
                    return@launch
                }

                val sig = TvUi.formatSignal(best.latencyMs)
                val sigInfo = if (sig.isNotBlank()) "（$sig）" else ""
                showCenterHint("已自动切至最佳信号源：${best.sourceName}$sigInfo")
                switchToCandidate(best, allSources)
            } catch (e: Exception) {
                showCenterHint("自动换源失败：${e.message}")
            } finally {
                isAutoSwitching = false
            }
        }
    }

    private fun switchToCandidate(picked: SearchResultItem, allSources: List<SourceConfig>) {
        val currentPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        showCenterHint("正在切换到 ${picked.sourceName}...")
        scope.launch {
            try {
                val url = picked.sourceUrl.ifBlank {
                    allSources.firstOrNull { it.key == picked.sourceKey }?.url ?: ""
                }
                val detail = LibreTvApi.fetchDetail(
                    this@PlayerActivity,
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
            .setItems(labels) { _, i -> applySpeed(values[i]) }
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
                refreshControlBarState()
                showCenterHint("画面比例：${labels[i]}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 遥控器按键处理 ====================

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val osdVisible = osdPanel.visibility == View.VISIBLE
        val barFocused = osdVisible && isControlBarFocused()

        // 焦点位于底部快捷栏时，←/→ 切换按钮、OK 点击按钮、↑/返回 收起快捷栏
        if (barFocused) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    resetOsdAutoHide()
                    return super.onKeyDown(keyCode, event)
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_BACK -> {
                    hideOsd()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    resetOsdAutoHide()
                    return true
                }
            }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                showOsd(focusControls = false)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-15_000L)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(15_000L)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_UP -> {
                // 直接呼出底部快捷栏并聚焦，无需弹出菜单框
                showOsd(focusControls = true)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                playNextEpisode()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_PAGE_UP -> {
                playPrevEpisode()
                return true
            }
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS -> {
                showPlayerMenu()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (osdVisible) {
                    hideOsd()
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
