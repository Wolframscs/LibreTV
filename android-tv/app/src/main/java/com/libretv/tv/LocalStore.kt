package com.libretv.tv

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * 本地持久化存储（SharedPreferences）：
 * - 运行模式（默认单机直连，无需电脑；可切换电脑服务端模式）
 * - 全局字体缩放（默认 1.25x 投影仪大字模式，支持 1.0x / 1.25x / 1.45x / 1.65x）
 * - 内置 15 个实测高速点播源（支持自定义增删与一键恢复）
 * - 观看历史、我的收藏、播放偏好、缓存管理
 */
object LocalStore {
    private const val PREFS_NAME = "libretv_tv_store"
    private const val KEY_STANDALONE_MODE = "standalone_mode_v1"
    private const val KEY_FONT_SCALE = "font_scale_v1"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_HISTORY = "watch_history_v1"
    private const val KEY_FAVORITES = "favorites_v1"
    private const val KEY_SOURCES = "sources_cache_v1"
    private const val KEY_AUTO_NEXT = "pref_auto_next"
    private const val KEY_AUTO_SWITCH_SOURCE = "pref_auto_switch_source"
    private const val KEY_SPEED = "pref_speed"
    private const val KEY_SKIP_INTRO = "pref_skip_intro"
    private const val KEY_SKIP_OUTRO = "pref_skip_outro"
    private const val KEY_RESIZE_MODE = "pref_resize_mode"
    private const val MAX_HISTORY = 100

    /** 内置 15 个实测可用高速点播源（单机直连模式下开箱即用，无需电脑） */
    val DEFAULT_SOURCES: List<SourceConfig> = listOf(
        SourceConfig(key = "ffzy", name = "非凡资源", url = "https://cj.ffzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "lzzy", name = "量子资源", url = "https://cj.lziapi.com/api.php/provide/vod"),
        SourceConfig(key = "bfzy", name = "暴风资源", url = "https://bfzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "wjzy", name = "无尽资源", url = "https://api.wujinapi.me/api.php/provide/vod"),
        SourceConfig(key = "jszy", name = "极速资源", url = "https://jszyapi.com/api.php/provide/vod"),
        SourceConfig(key = "gszy", name = "光速资源", url = "https://api.guangsuapi.com/api.php/provide/vod"),
        SourceConfig(key = "sdzy", name = "闪电资源", url = "https://sdzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "hnzy", name = "红牛资源", url = "https://www.hongniuzy2.com/api.php/provide/vod"),
        SourceConfig(key = "ukzy", name = "U酷资源", url = "https://api.ukuapi88.com/api.php/provide/vod"),
        SourceConfig(key = "ikzy", name = "爱坤资源", url = "https://ikunzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "mdzy", name = "魔都资源", url = "https://caiji.moduapi.cc/api.php/provide/vod"),
        SourceConfig(key = "jyzy", name = "金鹰资源", url = "https://jyzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "hhzy", name = "豪华资源", url = "https://hhzyapi.com/api.php/provide/vod"),
        SourceConfig(key = "ryzy", name = "如意资源", url = "https://cj.rycjapi.com/api.php/provide/vod"),
        SourceConfig(key = "z360", name = "360资源", url = "https://360zy.com/api.php/provide/vod")
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ==================== 运行模式与全局字号 ====================

    /** 默认开启纯单机直连模式（脱离电脑即可直接使用） */
    fun isStandaloneMode(ctx: Context): Boolean {
        return prefs(ctx).getBoolean(KEY_STANDALONE_MODE, true)
    }

    fun setStandaloneMode(ctx: Context, standalone: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_STANDALONE_MODE, standalone).apply()
    }

    /** 全局字体缩放比例（默认 1.25x 投影仪大字模式） */
    fun getFontScale(ctx: Context): Float {
        return prefs(ctx).getFloat(KEY_FONT_SCALE, 1.25f).coerceIn(0.9f, 2.0f)
    }

    fun saveFontScale(ctx: Context, scale: Float) {
        prefs(ctx).edit().putFloat(KEY_FONT_SCALE, scale.coerceIn(0.9f, 2.0f)).apply()
    }

    fun getFontScaleLabel(ctx: Context): String {
        val s = getFontScale(ctx)
        return when {
            s <= 1.05f -> "标准 (1.0x)"
            s <= 1.30f -> "大号 (1.25x · 投影仪推荐)"
            s <= 1.50f -> "特大 (1.45x · 远距离大屏)"
            else -> "超大 (1.65x · 极清大字)"
        }
    }

    // ==================== 服务器地址与点播源 ====================

    fun getServerUrl(ctx: Context): String {
        val saved = prefs(ctx).getString(KEY_SERVER_URL, null)?.trim()
        if (!saved.isNullOrEmpty()) return saved.trimEnd('/')
        return BuildConfig.DEFAULT_SERVER_URL.trim().trimEnd('/')
    }

    fun saveServerUrl(ctx: Context, raw: String): String {
        val normalized = normalizeUrl(raw)
        prefs(ctx).edit().putString(KEY_SERVER_URL, normalized).apply()
        return normalized
    }

    fun normalizeUrl(raw: String): String {
        var value = raw.trim().trimEnd('/')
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

    fun saveSources(ctx: Context, sources: List<SourceConfig>) {
        val arr = JSONArray()
        sources.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_SOURCES, arr.toString()).apply()
    }

    fun getSources(ctx: Context): List<SourceConfig> {
        val raw = prefs(ctx).getString(KEY_SOURCES, null)
        if (raw.isNullOrBlank()) return DEFAULT_SOURCES
        val parsed = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { SourceConfig.fromJson(arr.getJSONObject(it)) }
                .filter { it.url.isNotBlank() }
        }.getOrDefault(emptyList())
        return parsed.ifEmpty { DEFAULT_SOURCES }
    }

    fun addCustomSource(ctx: Context, name: String, url: String): List<SourceConfig> {
        val cleanName = name.trim().ifEmpty { "自定义源" }
        val cleanUrl = url.trim().trimEnd('/')
        val current = getSources(ctx).toMutableList()
        current.removeAll { it.url.equals(cleanUrl, ignoreCase = true) }
        val key = "custom_${System.currentTimeMillis()}"
        current.add(0, SourceConfig(key = key, name = cleanName, url = cleanUrl))
        saveSources(ctx, current)
        return current
    }

    fun resetDefaultSources(ctx: Context): List<SourceConfig> {
        saveSources(ctx, DEFAULT_SOURCES)
        return DEFAULT_SOURCES
    }

    // ==================== 观看历史 ====================

    fun getHistory(ctx: Context): List<HistoryItem> {
        val raw = prefs(ctx).getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { HistoryItem.fromJson(arr.getJSONObject(it)) }
                .sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    fun upsertHistory(ctx: Context, item: HistoryItem) {
        val list = getHistory(ctx).toMutableList()
        list.removeAll { it.sourceKey == item.sourceKey && it.vodId == item.vodId }
        list.add(0, item)
        val trimmed = list.take(MAX_HISTORY)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun findHistory(ctx: Context, sourceKey: String, vodId: String): HistoryItem? {
        return getHistory(ctx).firstOrNull { it.sourceKey == sourceKey && it.vodId == vodId }
    }

    fun clearHistory(ctx: Context) {
        prefs(ctx).edit().remove(KEY_HISTORY).apply()
    }

    // ==================== 我的收藏 ====================

    fun getFavorites(ctx: Context): List<FavoriteItem> {
        val raw = prefs(ctx).getString(KEY_FAVORITES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { FavoriteItem.fromJson(arr.getJSONObject(it)) }
                .sortedByDescending { it.addedAt }
        }.getOrDefault(emptyList())
    }

    fun isFavorite(ctx: Context, sourceKey: String, vodId: String): Boolean {
        return getFavorites(ctx).any { it.sourceKey == sourceKey && it.vodId == vodId }
    }

    /** 切换收藏状态，返回切换后的最新状态（true=已收藏） */
    fun toggleFavorite(ctx: Context, item: FavoriteItem): Boolean {
        val list = getFavorites(ctx).toMutableList()
        val existed = list.removeAll { it.sourceKey == item.sourceKey && it.vodId == item.vodId }
        if (!existed) {
            list.add(0, item)
        }
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_FAVORITES, arr.toString()).apply()
        return !existed
    }

    // ==================== 播放偏好 ====================

    fun getPlayerPrefs(ctx: Context): PlayerPrefs {
        val p = prefs(ctx)
        return PlayerPrefs(
            autoPlayNext = p.getBoolean(KEY_AUTO_NEXT, true),
            autoSwitchBestSource = p.getBoolean(KEY_AUTO_SWITCH_SOURCE, true),
            defaultSpeed = p.getFloat(KEY_SPEED, 1.0f),
            skipIntroSec = p.getInt(KEY_SKIP_INTRO, 0),
            skipOutroSec = p.getInt(KEY_SKIP_OUTRO, 0),
            resizeMode = p.getInt(KEY_RESIZE_MODE, 0)
        )
    }

    fun savePlayerPrefs(ctx: Context, pref: PlayerPrefs) {
        prefs(ctx).edit()
            .putBoolean(KEY_AUTO_NEXT, pref.autoPlayNext)
            .putBoolean(KEY_AUTO_SWITCH_SOURCE, pref.autoSwitchBestSource)
            .putFloat(KEY_SPEED, pref.defaultSpeed)
            .putInt(KEY_SKIP_INTRO, pref.skipIntroSec)
            .putInt(KEY_SKIP_OUTRO, pref.skipOutroSec)
            .putInt(KEY_RESIZE_MODE, pref.resizeMode)
            .apply()
    }

    // ==================== 缓存大小统计与清理 ====================

    fun getCacheSizeBytes(ctx: Context): Long {
        fun dirSize(f: File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        return dirSize(ctx.cacheDir) + dirSize(ctx.externalCacheDir)
    }

    fun clearAllCache(ctx: Context) {
        fun deleteChildren(dir: File?) {
            dir?.listFiles()?.forEach { it.deleteRecursively() }
        }
        deleteChildren(ctx.cacheDir)
        deleteChildren(ctx.externalCacheDir)
    }
}
