package com.libretv.tv

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * 本地持久化存储（SharedPreferences）：
 * - 服务器地址、预置源缓存
 * - 观看历史（最多保留 100 条，含集数与精确断点进度）
 * - 我的收藏（按 源+影片ID 去重）
 * - 播放偏好（倍速、跳过片头/片尾、自动连播、画面比例）
 * - 缓存目录大小统计与一键清理
 */
object LocalStore {
    private const val PREFS_NAME = "libretv_tv_store"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_HISTORY = "watch_history_v1"
    private const val KEY_FAVORITES = "favorites_v1"
    private const val KEY_SOURCES = "sources_cache_v1"
    private const val KEY_AUTO_NEXT = "pref_auto_next"
    private const val KEY_SPEED = "pref_speed"
    private const val KEY_SKIP_INTRO = "pref_skip_intro"
    private const val KEY_SKIP_OUTRO = "pref_skip_outro"
    private const val KEY_RESIZE_MODE = "pref_resize_mode"
    private const val MAX_HISTORY = 100

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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
        val raw = prefs(ctx).getString(KEY_SOURCES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { SourceConfig.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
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
            defaultSpeed = p.getFloat(KEY_SPEED, 1.0f),
            skipIntroSec = p.getInt(KEY_SKIP_INTRO, 0),
            skipOutroSec = p.getInt(KEY_SKIP_OUTRO, 0),
            resizeMode = p.getInt(KEY_RESIZE_MODE, 0)
        )
    }

    fun savePlayerPrefs(ctx: Context, pref: PlayerPrefs) {
        prefs(ctx).edit()
            .putBoolean(KEY_AUTO_NEXT, pref.autoPlayNext)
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
