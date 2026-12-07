package com.libretv.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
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
    }

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorDetailView: TextView

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var lastBackPressedMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            // 观影期间保持投影仪常亮
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            rootContainer = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#09090B"))
            }

            webView = createWebView()
            fullscreenContainer = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
            }
            errorOverlay = createErrorOverlay()

            rootContainer.addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            rootContainer.addView(
                fullscreenContainer,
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
            // 必须在 setContentView 之后再设置沉浸式全屏，否则 Android 11+ 部分机型调用 insetsController 会闪退
            rootContainer.post { applyImmersiveFullscreen() }

            val savedUrl = getServerUrl()
            if (savedUrl.isBlank()) {
                showServerUrlDialog(firstLaunch = true)
            } else {
                loadServerUrl(savedUrl)
            }
        } catch (t: Throwable) {
            // 兜底展示异常信息，避免在特殊 ROM 上直接无提示闪退
            val errorView = TextView(this).apply {
                setBackgroundColor(Color.parseColor("#09090B"))
                setTextColor(Color.WHITE)
                setPadding(48, 48, 48, 48)
                textSize = 14f
                text = "LibreTV 启动异常：\n${t.javaClass.name}: ${t.message}\n\n${t.stackTraceToString().take(1500)}"
            }
            setContentView(errorView)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        return WebView(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
            isFocusable = true
            isFocusableInTouchMode = true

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
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    applyImmersiveFullscreen()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        val reason = error?.description?.toString() ?: "无法连接到服务器"
                        showErrorOverlay(reason)
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) return
                    if (customView != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    customView = view
                    customViewCallback = callback
                    fullscreenContainer.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    fullscreenContainer.visibility = View.VISIBLE
                    webView.visibility = View.INVISIBLE
                    applyImmersiveFullscreen()
                }

                override fun onHideCustomView() {
                    exitVideoFullscreen()
                }
            }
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
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 15f
            gravity = Gravity.CENTER
        }

        val retryButton = Button(this).apply {
            text = "重试连接"
            setOnClickListener {
                hideErrorOverlay()
                val url = getServerUrl()
                if (url.isNotBlank()) loadServerUrl(url) else showServerUrlDialog(firstLaunch = false)
            }
        }

        val changeUrlButton = Button(this).apply {
            text = "修改服务器地址"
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
            setBackgroundColor(Color.parseColor("#EE09090B"))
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

    private fun showErrorOverlay(reason: String) {
        val current = getServerUrl()
        errorDetailView.text = "当前地址：$current\n错误：$reason\n\n请确认电脑已启动 LibreTV 且与投影仪在同一局域网（按遥控器菜单键也可随时修改地址）"
        errorOverlay.visibility = View.VISIBLE
        errorOverlay.requestFocus()
    }

    private fun hideErrorOverlay() {
        errorOverlay.visibility = View.GONE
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
        hideErrorOverlay()
        webView.loadUrl(url)
        webView.requestFocus()
    }

    private fun showTvMenuDialog() {
        val current = getServerUrl().ifBlank { "未设置" }
        val items = arrayOf(
            "修改服务器地址（当前：$current）",
            "刷新当前页面",
            "返回首页",
            "清理缓存并刷新"
        )
        AlertDialog.Builder(this)
            .setTitle("LibreTV 菜单")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showServerUrlDialog(firstLaunch = false)
                    1 -> {
                        hideErrorOverlay()
                        webView.reload()
                    }
                    2 -> {
                        val url = getServerUrl()
                        if (url.isNotBlank()) loadServerUrl(url)
                    }
                    3 -> {
                        webView.clearCache(true)
                        hideErrorOverlay()
                        webView.reload()
                        Toast.makeText(this, "已清理缓存", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showServerUrlDialog(firstLaunch: Boolean) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "例如 192.168.1.100:8080"
            setText(getServerUrl())
            setSelection(text.length)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("设置 LibreTV 服务器地址")
            .setMessage("请输入运行 LibreTV 的局域网电脑 IP（默认端口 8080），以后按遥控器「菜单键」可随时修改：")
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
        webView.visibility = View.VISIBLE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        applyImmersiveFullscreen()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!::webView.isInitialized) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_BOOKMARK -> {
                showTvMenuDialog()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (customView != null) {
                    exitVideoFullscreen()
                    return true
                }
                if (errorOverlay.visibility == View.VISIBLE) {
                    hideErrorOverlay()
                    return true
                }
                if (webView.canGoBack()) {
                    webView.goBack()
                    return true
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedMs < EXIT_INTERVAL_MS) {
                    finish()
                } else {
                    lastBackPressedMs = now
                    Toast.makeText(this, "再按一次返回键退出 LibreTV（菜单键可改地址）", Toast.LENGTH_SHORT).show()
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
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        if (::rootContainer.isInitialized) rootContainer.removeAllViews()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
