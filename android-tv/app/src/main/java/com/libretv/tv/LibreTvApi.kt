package com.libretv.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 直连电脑端 LibreTV REST API（http://192.168.1.5:8080/api/...）的轻量客户端。
 */
object LibreTvApi {

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 18_000

    fun proxyUrl(serverUrl: String, targetUrl: String): String {
        if (targetUrl.isBlank()) return ""
        if (targetUrl.startsWith(serverUrl)) return targetUrl
        val encoded = URLEncoder.encode(targetUrl, "UTF-8")
        return "${serverUrl.trimEnd('/')}/api/proxy?url=$encoded"
    }

    private fun getJson(urlStr: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            if (code !in 200..299) {
                val errMsg = runCatching { JSONObject(body).optString("error") }.getOrNull()
                throw IllegalStateException(
                    if (!errMsg.isNullOrBlank()) "$errMsg (HTTP $code)" else "请求失败 (HTTP $code)"
                )
            }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(urlStr: String, payload: JSONObject): JSONObject {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            if (code !in 200..299) {
                val errMsg = runCatching { JSONObject(body).optString("error") }.getOrNull()
                throw IllegalStateException(
                    if (!errMsg.isNullOrBlank()) "$errMsg (HTTP $code)" else "搜索失败 (HTTP $code)"
                )
            }
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    /** 读取服务端状态与预置点播源列表 */
    suspend fun fetchSources(serverUrl: String): List<SourceConfig> = withContext(Dispatchers.IO) {
        val json = getJson("${serverUrl.trimEnd('/')}/api/status")
        val arr = json.optJSONArray("defaultSources") ?: JSONArray()
        (0 until arr.length()).map { SourceConfig.fromJson(arr.getJSONObject(it)) }
    }

    /** 拉取豆瓣热门推荐（type=movie|tv, tag=热门/动漫/综艺等） */
    suspend fun fetchDouban(
        serverUrl: String,
        type: String,
        tag: String,
        pageStart: Int = 0,
        pageSize: Int = 25
    ): List<DoubanItem> = withContext(Dispatchers.IO) {
        val encTag = URLEncoder.encode(tag, "UTF-8")
        val url = "${serverUrl.trimEnd('/')}/api/douban?type=$type&tag=$encTag&pageStart=$pageStart&pageSize=$pageSize"
        val json = getJson(url)
        val arr = json.optJSONArray("items") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DoubanItem(
                id = o.optString("id"),
                title = o.optString("title"),
                cover = o.optString("cover"),
                rating = o.optString("rating"),
                isTv = o.optBoolean("isTv", type == "tv")
            )
        }
    }

    /** 拉取影视热榜（腾讯/爱奇艺/优酷/芒果TV/豆瓣周榜/百度热播剧） */
    suspend fun fetchHotList(
        serverUrl: String,
        listId: String
    ): List<DoubanItem> = withContext(Dispatchers.IO) {
        val encId = URLEncoder.encode(listId, "UTF-8")
        val url = "${serverUrl.trimEnd('/')}/api/hot-list?id=$encId"
        val json = getJson(url)
        val arr = json.optJSONArray("items") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DoubanItem(
                id = o.optString("id"),
                title = o.optString("title"),
                cover = o.optString("cover"),
                rating = o.optString("rating"),
                isTv = o.optBoolean("isTv", true)
            )
        }
    }

    /** 跨所有点播源聚合搜索 */
    suspend fun search(
        serverUrl: String,
        keyword: String,
        sources: List<SourceConfig>
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val srcArr = JSONArray()
        sources.forEach { srcArr.put(it.toJson()) }
        val body = JSONObject().apply {
            put("wd", keyword)
            put("sources", srcArr)
            put("filterAdult", true)
        }
        val json = postJson("${serverUrl.trimEnd('/')}/api/search", body)
        val arr = json.optJSONArray("list") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SearchResultItem(
                sourceKey = o.optString("sourceKey"),
                sourceName = o.optString("sourceName"),
                vodId = o.optString("vodId"),
                name = o.optString("name"),
                pic = o.optString("pic"),
                typeName = o.optString("typeName"),
                year = o.optString("year"),
                area = o.optString("area"),
                remarks = o.optString("remarks"),
                sourceUrl = o.optString("sourceUrl")
            )
        }
    }

    /** 拉取影片详情与剧集播放地址 */
    suspend fun fetchDetail(
        serverUrl: String,
        vodId: String,
        source: SourceConfig
    ): VideoDetail = withContext(Dispatchers.IO) {
        val encId = URLEncoder.encode(vodId, "UTF-8")
        val encSource = URLEncoder.encode(source.toJson().toString(), "UTF-8")
        val url = "${serverUrl.trimEnd('/')}/api/detail?id=$encId&source=$encSource"
        val json = getJson(url)
        val epArr = json.optJSONArray("episodes") ?: JSONArray()
        val episodes = (0 until epArr.length()).map { epArr.optString(it) }.filter { it.isNotBlank() }
        val infoObj = json.optJSONObject("videoInfo") ?: JSONObject()
        val info = VideoInfo(
            title = infoObj.optString("title"),
            cover = infoObj.optString("cover"),
            desc = infoObj.optString("desc"),
            typeName = infoObj.optString("typeName"),
            year = infoObj.optString("year"),
            area = infoObj.optString("area"),
            director = infoObj.optString("director"),
            actor = infoObj.optString("actor"),
            remarks = infoObj.optString("remarks"),
            sourceKey = infoObj.optString("sourceKey").ifBlank { source.key },
            sourceName = infoObj.optString("sourceName").ifBlank { source.name },
            sourceUrl = infoObj.optString("sourceUrl").ifBlank { source.url }
        )
        VideoDetail(episodes = episodes, videoInfo = info)
    }
}
