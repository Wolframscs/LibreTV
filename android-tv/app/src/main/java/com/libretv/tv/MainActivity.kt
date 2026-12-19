package com.libretv.tv

import android.annotation.SuppressLint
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
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val PREFS_NAME = "libretv_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val EXIT_INTERVAL_MS = 2000L
        private const val LOAD_TIMEOUT_MS = 15_000L
    }

    private lateinit var rootContainer: FrameLayout
    private var webView: WebView? = null
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingStatusView: TextView
    private lateinit var loadingKernelView: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorDetailView: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var loadTimeoutRunnable: Runnable? = null
    private var pageLoadedOnce = false
    private var lastJsError: String = ""
    private var webViewKernelInfo: String = "检测中..."

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var lastBackPressedMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            // 观影期间保持屏幕常亮
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            rootContainer = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#0F172A"))
            }

            fullscreenContainer = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
            }
            loadingOverlay = createLoadingOverlay()
            errorOverlay = createErrorOverlay()

            // 先渲染纯原生加载界面，绝不在 setContentView 之前创建 WebView（避免投影仪 WebView 阻塞导致纯黑屏）
            rootContainer.addView(
                fullscreenContainer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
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
            loadingStatusView.text = "步骤 1/3：正在检测系统 WebView 组件..."
            loadingKernelView.text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

            // 必须在 setContentView 之后再设置沉浸式全屏，并延迟初始化 WebView，确保首帧立刻可见
            rootContainer.post { applyImmersiveFullscreen() }
            mainHandler.postDelayed({ initWebViewAndStart() }, 250L)
        } catch (t: Throwable) {
            showFatalScreen("onCreate 异常", t)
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

    private fun initWebViewAndStart() {
        try {
            // 先检测系统是否安装了 WebView 包（Android 8.0+）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val pkg = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
                if (pkg == null) {
                    hideLoadingOverlay()
                    showErrorOverlay("当前投影仪系统未安装 Android System WebView 组件，无法运行网页内核。")
                    return
                }
                webViewKernelInfo = "${pkg.packageName} (${pkg.versionName})"
                loadingKernelView.text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n组件：$webViewKernelInfo"
            }

            loadingStatusView.text = "步骤 2/3：正在初始化 WebView 内核..."
            val wv = createWebView()
            webView = wv
            val uaKernel = extractKernelVersion(wv.settings.userAgentString)
            webViewKernelInfo = if (webViewKernelInfo.startsWith("检测")) uaKernel else "$uaKernel · $webViewKernelInfo"
            loadingKernelView.text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n内核：$webViewKernelInfo"

            // 将 WebView 放在最底层（loadingOverlay 之下）
            rootContainer.addView(
                wv,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            loadingStatusView.text = "步骤 3/3：准备连接服务器..."
            val savedUrl = getServerUrl()
            if (savedUrl.isBlank()) {
                hideLoadingOverlay()
                showServerUrlDialog(firstLaunch = true)
            } else {
                loadServerUrl(savedUrl)
            }
        } catch (t: Throwable) {
            hideLoadingOverlay()
            showErrorOverlay("WebView 初始化失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun extractKernelVersion(ua: String?): String {
        if (ua.isNullOrBlank()) return "未知"
        val match = Regex("Chrome/([0-9.]+)").find(ua)
        return if (match != null) "Chrome ${match.groupValues[1]}" else ua.take(60)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        return WebView(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
            isFocusable = true
            isFocusableInTouchMode = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
                allowFileAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString() ?: return false
                    return if (target.startsWith("http://") || target.startsWith("https://")) {
                        false
                    } else {
                        true
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageLoadedOnce = true
                    cancelLoadTimeout()
                    hideLoadingOverlay()
                    applyImmersiveFullscreen()
                    // 若页面加载完但捕获到了严重 JS 语法错（旧版 WebView 常见），给出提示
                    if (lastJsError.contains("SyntaxError", ignoreCase = true)) {
                        showErrorOverlay("投影仪内置 WebView 版本过旧，无法解析页面脚本。\nJS 报错：$lastJsError")
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        cancelLoadTimeout()
                        hideLoadingOverlay()
                        val code = error?.errorCode ?: 0
                        val reason = error?.description?.toString() ?: "无法连接到服务器"
                        showErrorOverlay("$reason (code=$code)")
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    super.onProgressChanged(view, newProgress)
                    if (loadingOverlay.visibility == View.VISIBLE) {
                        loadingStatusView.text = "正在连接 ${getServerUrl()}  ($newProgress%)"
                    }
                    if (newProgress >= 90 && pageLoadedOnce) {
                        hideLoadingOverlay()
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        val msg = consoleMessage.message() ?: ""
                        if (msg.isNotBlank()) {
                            lastJsError = msg.take(240)
                        }
                    }
                    return super.onConsoleMessage(consoleMessage)
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) return
                    if (customView != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    customView = view
                    customViewCallback = callback
                    // 视频全屏时自动切换为横屏，退出后恢复自适应
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    fullscreenContainer.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    fullscreenContainer.visibility = View.VISIBLE
                    webView?.visibility = View.INVISIBLE
                    applyImmersiveFullscreen()
                }

                override fun onHideCustomView() {
                    exitVideoFullscreen()
                }
            }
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
            text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ·  内核：$webViewKernelInfo"
            setTextColor(Color.parseColor("#71717A"))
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
        loadingKernelView.text = "系统：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ·  内核：$webViewKernelInfo"
        loadingOverlay.visibility = View.VISIBLE
        loadingOverlay.requestFocus()
    }

    private fun hideLoadingOverlay() {
        loadingOverlay.visibility = View.GONE
    }

    private fun showErrorOverlay(reason: String) {
        val current = getServerUrl()
        val jsHint = if (lastJsError.isNotBlank()) "\n页面报错：$lastJsError" else ""
        errorDetailView.text =
            "当前地址：$current\n" +
            "系统内核：Android ${Build.VERSION.RELEASE} · $webViewKernelInfo\n" +
            "原因：$reason$jsHint\n\n" +
            "请确认：\n1. 电脑已启动 LibreTV 且与投影仪在同一局域网 Wi-Fi\n" +
            "2. 按遥控器「菜单键」或长按「返回键」可随时修改服务器地址"
        errorOverlay.visibility = View.VISIBLE
        errorOverlay.requestFocus()
    }

    private fun hideErrorOverlay() {
        errorOverlay.visibility = View.GONE
    }

    private fun startLoadTimeout(url: String) {
        cancelLoadTimeout()
        val task = Runnable {
            if (!pageLoadedOnce && loadingOverlay.visibility == View.VISIBLE) {
                webView?.stopLoading()
                hideLoadingOverlay()
                showErrorOverlay("连接超时（15 秒未响应），请检查投影仪与电脑是否在同一局域网或电脑防火墙是否放行 8080 端口")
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
        // 纯 IPv4 且未带端口时默认补 :8080
        val ipv4WithoutPort = Regex("^https?://\\d{1,3}(\\.\\d{1,3}){3}$", RegexOption.IGNORE_CASE)
        if (ipv4WithoutPort.matches(value)) {
            value = "$value:8080"
        }
        return value
    }

    private fun loadServerUrl(url: String) {
        pageLoadedOnce = false
        lastJsError = ""
        hideErrorOverlay()
        showLoadingOverlay(url)
        startLoadTimeout(url)
        webView?.loadUrl(url)
    }

    private fun showTvMenuDialog() {
        val current = getServerUrl().ifBlank { "未设置" }
        val items = arrayOf(
            "修改服务器地址（当前：$current）",
            "刷新当前页面",
            "返回首页",
            "清理缓存并刷新",
            "查看设备内核信息（$webViewKernelInfo）"
        )
        AlertDialog.Builder(this)
            .setTitle("LibreTV 菜单")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showServerUrlDialog(firstLaunch = false)
                    1 -> {
                        hideErrorOverlay()
                        webView?.reload()
                    }
                    2 -> {
                        val url = getServerUrl()
                        if (url.isNotBlank()) loadServerUrl(url)
                    }
                    3 -> {
                        webView?.clearCache(true)
                        hideErrorOverlay()
                        webView?.reload()
                        Toast.makeText(this, "已清理缓存", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        Toast.makeText(
                            this,
                            "Android ${Build.VERSION.RELEASE} / $webViewKernelInfo",
                            Toast.LENGTH_LONG
                        ).show()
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

    private fun exitVideoFullscreen() {
        val view = customView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        webView?.visibility = View.VISIBLE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        applyImmersiveFullscreen()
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
                if (customView != null) {
                    exitVideoFullscreen()
                    return true
                }
                if (::errorOverlay.isInitialized && errorOverlay.visibility == View.VISIBLE) {
                    hideErrorOverlay()
                    return true
                }
                if (webView?.canGoBack() == true) {
                    webView?.goBack()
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

    override fun onPause() {
        super.onPause()
        webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onDestroy() {
        cancelLoadTimeout()
        if (::rootContainer.isInitialized) rootContainer.removeAllViews()
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
