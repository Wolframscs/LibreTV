package com.libretv.tv

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.ImageView
import coil.load

/**
 * TV 大屏视觉工具：
 * 统一深色影院主题 + 高对比度蓝色焦点边框 + 焦点平滑缩放动画 + 全局投影仪字号缩放。
 */
object TvUi {
    val BG_ROOT = Color.parseColor("#09090B")
    val BG_SURFACE = Color.parseColor("#18181B")
    val BG_CARD = Color.parseColor("#1F2026")
    val BG_ACCENT = Color.parseColor("#2563EB")
    val BORDER_FOCUS = Color.parseColor("#60A5FA")
    val BORDER_SUBTLE = Color.parseColor("#27272A")
    val TEXT_PRIMARY = Color.parseColor("#FAFAFA")
    val TEXT_SECONDARY = Color.parseColor("#A1A1AA")
    val TEXT_ACCENT = Color.parseColor("#93C5FD")

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun dp(ctx: Context, value: Int): Int = (value * ctx.resources.displayMetrics.density).toInt()

    /** 根据用户设置的全局字号倍数缩放 SP 字体大小（默认 1.25x 投影仪大字） */
    fun sp(ctx: Context, baseSp: Float): Float = baseSp * LocalStore.getFontScale(ctx)

    /** 统一加载海报图片：单机模式下自动给豆瓣封面附加 Referer，防止防盗链裂图 */
    fun loadPoster(imageView: ImageView, url: String) {
        if (url.isBlank()) {
            imageView.setImageDrawable(null)
            return
        }
        imageView.load(url) {
            crossfade(true)
            addHeader("User-Agent", BROWSER_UA)
            if (url.contains("doubanio.com", ignoreCase = true)) {
                addHeader("Referer", "https://movie.douban.com/")
            }
        }
    }

    fun roundedBg(
        ctx: Context,
        fillColor: Int,
        radiusDp: Int = 8,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, radiusDp).toFloat()
        setColor(fillColor)
        if (strokeDp > 0) setStroke(dp(ctx, strokeDp), strokeColor)
    }

    /** 标准 TV 按钮背景：默认深灰 / 获焦亮蓝高亮边框 */
    fun tvButtonBg(ctx: Context, primary: Boolean = false, active: Boolean = false): StateListDrawable {
        val normalFill = when {
            primary -> BG_ACCENT
            active -> Color.parseColor("#1E3A8A")
            else -> BG_CARD
        }
        val normalStroke = if (active) BORDER_FOCUS else BORDER_SUBTLE
        val normal = roundedBg(ctx, normalFill, radiusDp = 8, strokeColor = normalStroke, strokeDp = 1)
        val focused = roundedBg(
            ctx,
            if (primary) Color.parseColor("#3B82F6") else Color.parseColor("#1D4ED8"),
            radiusDp = 8,
            strokeColor = Color.WHITE,
            strokeDp = 2
        )
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    /** 海报卡片背景：获焦时亮白/蓝粗边框 */
    fun tvCardBg(ctx: Context): StateListDrawable {
        val normal = roundedBg(ctx, BG_CARD, radiusDp = 10, strokeColor = BORDER_SUBTLE, strokeDp = 1)
        val focused = roundedBg(ctx, Color.parseColor("#1E293B"), radiusDp = 10, strokeColor = BORDER_FOCUS, strokeDp = 3)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    /** 给 TV 焦点控件附加平滑放大动效 */
    fun attachFocusScale(view: View, scale: Float = 1.05f) {
        view.setOnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) scale else 1.0f)
                .scaleY(if (hasFocus) scale else 1.0f)
                .setDuration(120)
                .start()
            v.elevation = if (hasFocus) 12f else 0f
        }
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSec = ms / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    fun formatQualityHeight(height: Int): String = when {
        height >= 2000 -> "4K"
        height >= 1350 -> "2K"
        height >= 960 -> "1080P"
        height >= 640 -> "720P"
        height >= 440 -> "480P"
        height > 0 -> "${height}P"
        else -> ""
    }

    /** 将响应延迟（毫秒）格式化为直观的信号强度标签 */
    fun formatSignal(latencyMs: Long): String = when {
        latencyMs < 0L -> ""
        latencyMs < 400L -> "🟢 极速 ${latencyMs}ms"
        latencyMs < 1000L -> "🟡 良好 ${latencyMs}ms"
        latencyMs < 2500L -> "🟠 较慢 ${String.format("%.1fs", latencyMs / 1000f)}"
        else -> "🔴 信号差 ${String.format("%.1fs", latencyMs / 1000f)}"
    }
}
