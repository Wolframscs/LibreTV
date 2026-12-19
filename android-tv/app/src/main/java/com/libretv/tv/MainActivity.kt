package com.libretv.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError

class MainActivity : Activity() {

    companion object {
        private const val PREFS_NAME = "libretv_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val EXIT_INTERVAL_MS = 2000L
        private const val LOAD_TIMEOUT_MS = 20_000L
        private const val ENGINE_LABEL = "GeckoView 130（内置现代内核）"
    }

    private lateinit var rootContainer: FrameLayout
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingStatusView: TextView
    private lateinit var loadingKernelView: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorDetailView: TextView

    private var geckoView: GeckoView? = null
    private var geckoSession: GeckoSession? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var loadTimeoutRunnable: Runnable? = null
    private var pageLoadedOnce = false
    private var canGoBackState = false
    private var isVideoFullscreen = false
    private var lastBackPressedMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            // 观影期间保持屏幕常亮
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            rootContainer = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#0F172A"))
            }

            loadingOverlay = createLoadingOverlay()
            errorOverlay = createErrorOverlay()

            rootContainer.addView(
                loadingOverlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            rootContainer.addView(
                errorOverlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            setContentView(rootContainer)
            loadingStatusView.text = "正在启动内置浏览器内核..."
            loadingKernelView.text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ·  $ENGINE_LABEL"

            rootContainer.post { applyImmersiveFullscreen() }
            mainHandler.postDelayed({ initGeckoAndStart() }, 150L)
        } catch (t: Throwable) {
            showFatalScreen("启动异常", t)
        }
    }

    private fun showFatalScreen(stage: String, t: Throwable) {
        val errorView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            setTextColor(Color.WHITE)
            setPadding(48, 48, 48, 48)
            textSize = 15f
            text = "LibreTV $stage：\n${t.javaClass.name}: ${t.message}\n\n${t.stackTraceToString().take(1500)}"
        }
        setContentView(errorView)
    }

    private fun initGeckoAndStart() {
        try {
            val runtime = GeckoRuntime.getDefault(this)
            val session = GeckoSession()

            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    canGoBackState = canGoBack
                }

                override fun onLoadError(
                    session: GeckoSession,
                    uri: String?,
                    error: WebRequestError
                ): GeckoResult<String>? {
                    mainHandler.post {
                        cancelLoadTimeout()
                        hideLoadingOverlay()
                        showErrorOverlay("加载失败（category=${error.category}, code=${error.code}）")
                    }
                    return null
                }
            }

            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    mainHandler.post {
                        if (loadingOverlay.visibility == View.VISIBLE) {
                            loadingStatusView.text = "正在连接 ${getServerUrl()}  ($progress%)"
                        }
                    }
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    mainHandler.post {
                        if (success) {
                            pageLoadedOnce = true
                            cancelLoadTimeout()
                            hideLoadingOverlay()
                            applyImmersiveFullscreen()
                        }
                    }
                }
            }

            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                    mainHandler.post {
                        isVideoFullscreen = fullScreen
                        requestedOrientation = if (fullScreen) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                        applyImmersiveFullscreen()
                    }
                }
            }

            session.permissionDelegate = object : GeckoSession.PermissionDelegate {
                override fun onContentPermissionRequest(
                    session: GeckoSession,
                    perm: GeckoSession.PermissionDelegate.ContentPermission
                ): GeckoResult<Int>? {
                    return when (perm.permission) {
                        GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                        GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> {
                            GeckoResult.fromValue(
                                GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                            )
                        }
                        else -> super.onContentPermissionRequest(session, perm)
                    }
                }
            }

            session.open(runtime)
            val gv = GeckoView(this).apply {
                isFocusable = true
                isFocusableInTouchMode = true
                setSession(session)
            }

            geckoSession = session
            geckoView = gv

            rootContainer.addView(
                gv,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val savedUrl = getServerUrl()
            if (savedUrl.isBlank()) {
                hideLoadingOverlay()
                showServerUrlDialog(firstLaunch = true)
            } else {
                loadServerUrl(savedUrl)
            }
        } catch (t: Throwable) {
            hideLoadingOverlay()
            showErrorOverlay("内置浏览器引擎初始化失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun createLoadingOverlay(): LinearLayout {
        val density = resources.displayMetrics.density
        val pad = (32 * density).toInt()
        val gap = (14 * density).toInt()

        val titleView = TextView(this).apply {
            text = "LibreTV"
            setTextColor(Color.WHITE)
            textSize = 28f
            gravity = Gravity.CENTER
        }

        loadingStatusView = TextView(this).apply {
            text = "正在连接服务器..."
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = 16f
            gravity = Gravity.CENTER
        }

        loadingKernelView = TextView(this).apply {
            text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ·  $ENGINE_LABEL"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            gravity = Gravity.CENTER
        }

        val changeUrlBtn = Button(this).apply {
            text = "修改服务器地址"
            isFocusable = true
            setOnClickListener { showServerUrlDialog(firstLaunch = false) }
        }

        val retryBtn = Button(this).apply {
            text = "重新加载"
            isFocusable = true
            setOnClickListener {
                val url = getServerUrl()
                if (url.isNotBlank()) loadServerUrl(url) else showServerUrlDialog(firstLaunch = false)
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(retryBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
            addView(changeUrlBtn, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FF0F172A"))
            setPadding(pad, pad, pad, pad)
            visibility = View.VISIBLE
            addView(titleView)
            addView(loadingStatusView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gap })
            addView(loadingKernelView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap / 2
                bottomMargin = gap * 2
            })
            addView(btnRow)
        }
    }

    private fun createErrorOverlay(): LinearLayout {
        val density = resources.displayMetrics.density
        val pad = (32 * density).toInt()
        val gap = (16 * density).toInt()

        val titleView = TextView(this).apply {
            text = "无法连接到 LibreTV 服务器"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
        }

        errorDetailView = TextView(this).apply {
            setTextColor(Color.parseColor("#D4D4D8"))
            textSize = 15f
            gravity = Gravity.CENTER
        }

        val retryButton = Button(this).apply {
            text = "重试连接"
            isFocusable = true
            setOnClickListener {
                hideErrorOverlay()
                val url = getServerUrl()
                if (url.isNotBlank()) loadServerUrl(url) else showServerUrlDialog(firstLaunch = false)
            }
        }

        val changeUrlButton = Button(this).apply {
            text = "修改服务器地址"
            isFocusable = true
            setOnClickListener {
                showServerUrlDialog(firstLaunch = false)
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(retryButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = gap })
            addView(changeUrlButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F509090B"))
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
            addView(titleView)
            addView(errorDetailView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap / 2
                bottomMargin = gap
            })
            addView(btnRow)
        }
    }

    private fun showLoadingOverlay(url: String) {
        loadingStatusView.text = "正在连接 $url  (0%)"
        loadingOverlay.visibility = View.VISIBLE
        loadingOverlay.requestFocus()
    }

    private fun hideLoadingOverlay() {
        loadingOverlay.visibility = View.GONE
        geckoView?.requestFocus()
    }

    private fun showErrorOverlay(reason: String) {
        val current = getServerUrl()
        errorDetailView.text =
            "当前地址：$current\n" +
            "运行环境：Android ${Build.VERSION.RELEASE} · $ENGINE_LABEL\n" +
            "原因：$reason\n\n" +
            "请确认：\n1. 电脑已启动 LibreTV 且与投影仪在同一局域网 Wi-Fi\n" +
            "2. 按遥控器「菜单键」或长按「返回键」可随时修改服务器地址"
        errorOverlay.visibility = View.VISIBLE
        errorOverlay.requestFocus()
    }

    private fun hideErrorOverlay() {
        errorOverlay.visibility = View.GONE
    }

    private fun startLoadTimeout() {
        cancelLoadTimeout()
        val task = Runnable {
            if (!pageLoadedOnce && loadingOverlay.visibility == View.VISIBLE) {
                geckoSession?.stop()
                hideLoadingOverlay()
                showErrorOverlay("连接超时（20 秒未响应），请检查电脑 LibreTV 是否已启动或局域网 IP 是否变动")
            }
        }
        loadTimeoutRunnable = task
        mainHandler.postDelayed(task, LOAD_TIMEOUT_MS)
    }

    private fun cancelLoadTimeout() {
        loadTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        loadTimeoutRunnable = null
    }

    private fun getServerUrl(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_SERVER_URL, null)?.trim()
        if (!saved.isNullOrEmpty()) return saved
        return BuildConfig.DEFAULT_SERVER_URL.trim()
    }

    private fun saveServerUrl(url: String) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERVER_URL, url)
            .apply()
    }

    private fun normalizeServerUrl(raw: String): String {
        var value = raw.trim()
        if (value.isEmpty()) return ""
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            value = "http://$value"
        }
        val ipv4WithoutPort = Regex("^https?://\\d{1,3}(\\.\\d{1,3}){3}$", RegexOption.IGNORE_CASE)
        if (ipv4WithoutPort.matches(value)) {
            value = "$value:8080"
        }
        return value
    }

    private fun loadServerUrl(url: String) {
        pageLoadedOnce = false
        hideErrorOverlay()
        showLoadingOverlay(url)
        startLoadTimeout()
        geckoSession?.loadUri(url)
    }

    private fun showTvMenuDialog() {
        val current = getServerUrl().ifBlank { "未设置" }
        val items = arrayOf(
            "修改服务器地址（当前：$current）",
            "刷新当前页面",
            "返回首页"
        )
        AlertDialog.Builder(this)
            .setTitle("LibreTV 菜单")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showServerUrlDialog(firstLaunch = false)
                    1 -> {
                        hideErrorOverlay()
                        geckoSession?.reload()
                    }
                    2 -> {
                        val url = getServerUrl()
                        if (url.isNotBlank()) loadServerUrl(url)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showServerUrlDialog(firstLaunch: Boolean) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "例如 192.168.1.5:8080"
            setText(getServerUrl())
            setSelection(text.length)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("设置 LibreTV 服务器地址")
            .setMessage("请输入运行 LibreTV 的局域网电脑 IP（默认端口 8080），以后按遥控器「菜单键」或长按「返回键」可随时修改：")
            .setView(input)
            .setPositiveButton("确定") { _, _ ->
                val normalized = normalizeServerUrl(input.text.toString())
                if (normalized.isEmpty()) {
                    Toast.makeText(this, "地址不能为空", Toast.LENGTH_SHORT).show()
                    if (firstLaunch) showServerUrlDialog(firstLaunch = true)
                    return@setPositiveButton
                }
                saveServerUrl(normalized)
                loadServerUrl(normalized)
            }

        if (!firstLaunch) {
            builder.setNegativeButton("取消", null)
        } else {
            builder.setCancelable(false)
        }

        builder.show()
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            showTvMenuDialog()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_BOOKMARK -> {
                showTvMenuDialog()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                event?.startTracking()
                if (isVideoFullscreen) {
                    geckoSession?.exitFullScreen()
                    return true
                }
                if (::errorOverlay.isInitialized && errorOverlay.visibility == View.VISIBLE) {
                    hideErrorOverlay()
                    return true
                }
                if (canGoBackState) {
                    geckoSession?.goBack()
                    return true
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedMs < EXIT_INTERVAL_MS) {
                    finish()
                } else {
                    lastBackPressedMs = now
                    Toast.makeText(this, "再按一次返回键退出（菜单键或长按返回可改地址）", Toast.LENGTH_SHORT).show()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { controller ->
                    controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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

    override fun onDestroy() {
        cancelLoadTimeout()
        geckoSession?.close()
        geckoSession = null
        geckoView = null
        super.onDestroy()
    }
}
