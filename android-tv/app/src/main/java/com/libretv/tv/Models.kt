package com.libretv.tv

import org.json.JSONObject

data class SourceConfig(
    val key: String,
    val name: String,
    val url: String,
    val detail: String? = null,
    val isAdult: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("name", name)
        put("url", url)
        if (!detail.isNullOrBlank()) put("detail", detail)
        if (isAdult) put("isAdult", true)
    }

    companion object {
        fun fromJson(obj: JSONObject): SourceConfig = SourceConfig(
            key = obj.optString("key"),
            name = obj.optString("name"),
            url = obj.optString("url"),
            detail = obj.optString("detail").ifBlank { null },
            isAdult = obj.optBoolean("isAdult", false)
        )
    }
}

data class DoubanItem(
    val id: String,
    val title: String,
    val cover: String,
    val rating: String = "",
    val isTv: Boolean = false
)

data class SearchResultItem(
    val sourceKey: String,
    val sourceName: String,
    val vodId: String,
    val name: String,
    val pic: String = "",
    val typeName: String = "",
    val year: String = "",
    val area: String = "",
    val remarks: String = "",
    val sourceUrl: String = "",
    /** 响应延迟（毫秒），-1 表示未知，越小信号越好 */
    val latencyMs: Long = -1L
)

data class VideoInfo(
    val title: String,
    val cover: String,
    val desc: String,
    val typeName: String,
    val year: String,
    val area: String,
    val director: String,
    val actor: String,
    val remarks: String,
    val sourceKey: String,
    val sourceName: String,
    val sourceUrl: String
)

data class VideoDetail(
    val episodes: List<String>,
    val videoInfo: VideoInfo
)

data class HistoryItem(
    val sourceKey: String,
    val sourceName: String,
    val sourceUrl: String,
    val vodId: String,
    val title: String,
    val pic: String,
    val episodeIndex: Int,
    val totalEpisodes: Int,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sourceKey", sourceKey)
        put("sourceName", sourceName)
        put("sourceUrl", sourceUrl)
        put("vodId", vodId)
        put("title", title)
        put("pic", pic)
        put("episodeIndex", episodeIndex)
        put("totalEpisodes", totalEpisodes)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = HistoryItem(
            sourceKey = o.optString("sourceKey"),
            sourceName = o.optString("sourceName"),
            sourceUrl = o.optString("sourceUrl"),
            vodId = o.optString("vodId"),
            title = o.optString("title"),
            pic = o.optString("pic"),
            episodeIndex = o.optInt("episodeIndex", 0),
            totalEpisodes = o.optInt("totalEpisodes", 0),
            positionMs = o.optLong("positionMs", 0L),
            durationMs = o.optLong("durationMs", 0L),
            updatedAt = o.optLong("updatedAt", 0L)
        )
    }
}

data class FavoriteItem(
    val sourceKey: String,
    val sourceName: String,
    val sourceUrl: String,
    val vodId: String,
    val title: String,
    val pic: String,
    val remarks: String,
    val year: String,
    val addedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sourceKey", sourceKey)
        put("sourceName", sourceName)
        put("sourceUrl", sourceUrl)
        put("vodId", vodId)
        put("title", title)
        put("pic", pic)
        put("remarks", remarks)
        put("year", year)
        put("addedAt", addedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = FavoriteItem(
            sourceKey = o.optString("sourceKey"),
            sourceName = o.optString("sourceName"),
            sourceUrl = o.optString("sourceUrl"),
            vodId = o.optString("vodId"),
            title = o.optString("title"),
            pic = o.optString("pic"),
            remarks = o.optString("remarks"),
            year = o.optString("year"),
            addedAt = o.optLong("addedAt", 0L)
        )
    }
}

data class PlayerPrefs(
    val autoPlayNext: Boolean = true,
    val autoSwitchBestSource: Boolean = true,
    val defaultSpeed: Float = 1.0f,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    /** 0=自适应(FIT), 1=铺满裁切(ZOOM), 2=拉伸填充(FILL) */
    val resizeMode: Int = 0
)

/** 首页海报网格统一展示模型 */
data class PosterCard(
    val title: String,
    val cover: String,
    val badgeTopRight: String = "",
    val subtitle: String = "",
    val doubanItem: DoubanItem? = null,
    val searchItem: SearchResultItem? = null,
    val historyItem: HistoryItem? = null,
    val favoriteItem: FavoriteItem? = null
)
