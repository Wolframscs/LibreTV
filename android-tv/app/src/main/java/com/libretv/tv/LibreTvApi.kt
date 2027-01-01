package com.libretv.tv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * LibreTV 双模式网络引擎：
 * 1. 纯单机直连模式（默认，完全脱离电脑）：直接请求四大视频平台热榜、豆瓣推荐、60s 周榜及 15 个 MacCMS 点播源；
 * 2. 电脑服务端模式（可选）：经局域网或云端 LibreTV 服务器转发。
 */
object LibreTvApi {

    private const val CONNECT_TIMEOUT_MS = 7_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val SOURCE_TIMEOUT_MS = 6_000
    private const val HOT_CACHE_TTL_MS = 30 * 60 * 1000L

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val ADULT_KEYWORDS = listOf("伦理", "福利", "里番", "色情", "成人", "写真", "情色", "AV", "三级")

    private data class CacheEntry(val items: List<DoubanItem>, val expireAt: Long)
    private val hotListCache = ConcurrentHashMap<String, CacheEntry>()
    private val tencentPageContexts = ConcurrentHashMap<String, JSONObject>()
    private val youkuSessions = ConcurrentHashMap<String, JSONObject>()

    /** 标识哪些榜单支持无限/多页翻页加载 */
    fun supportsHotListPaging(listId: String): Boolean {
        return listId.startsWith("tencent_") ||
            listId.startsWith("iqiyi_") ||
            listId.startsWith("youku_") ||
            listId.startsWith("mango_")
    }

    fun normalizeImageUrl(raw: String?): String {
        val t = raw?.trim() ?: return ""
        if (t.isEmpty()) return ""
        return when {
            t.startsWith("//") -> "https:$t"
            t.startsWith("http://") -> "https://${t.removePrefix("http://")}"
            else -> t
        }
    }

    /** 统一图片/流地址包装：单机模式直接返回原始地址，服务端模式走 /api/proxy */
    fun proxyUrl(ctx: Context, targetUrl: String): String {
        val clean = normalizeImageUrl(targetUrl)
        if (clean.isBlank()) return ""
        if (LocalStore.isStandaloneMode(ctx)) return clean
        val serverUrl = LocalStore.getServerUrl(ctx)
        if (clean.startsWith(serverUrl)) return clean
        val encoded = URLEncoder.encode(clean, "UTF-8")
        return "${serverUrl.trimEnd('/')}/api/proxy?url=$encoded"
    }

    private fun httpGet(
        urlStr: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = READ_TIMEOUT_MS
    ): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS.coerceAtMost(timeoutMs)
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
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
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(
        urlStr: String,
        payload: JSONObject,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = READ_TIMEOUT_MS
    ): String {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS.coerceAtMost(timeoutMs)
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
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
                    if (!errMsg.isNullOrBlank()) "$errMsg (HTTP $code)" else "请求失败 (HTTP $code)"
                )
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    // ==================== 1. 点播源列表 ====================

    suspend fun fetchSources(ctx: Context): List<SourceConfig> = withContext(Dispatchers.IO) {
        if (LocalStore.isStandaloneMode(ctx)) {
            return@withContext LocalStore.getSources(ctx)
        }
        val serverUrl = LocalStore.getServerUrl(ctx)
        val json = JSONObject(httpGet("${serverUrl.trimEnd('/')}/api/status"))
        val arr = json.optJSONArray("defaultSources") ?: JSONArray()
        val remote = (0 until arr.length()).map { SourceConfig.fromJson(arr.getJSONObject(it)) }
        remote.ifEmpty { LocalStore.getSources(ctx) }
    }

    // ==================== 2. 豆瓣推荐 ====================

    suspend fun fetchDouban(
        ctx: Context,
        type: String,
        tag: String,
        pageStart: Int = 0,
        pageSize: Int = 25
    ): List<DoubanItem> = withContext(Dispatchers.IO) {
        val normTag = if (tag == "动漫") (if (type == "tv") "日本动画" else "动画") else tag
        if (!LocalStore.isStandaloneMode(ctx)) {
            val serverUrl = LocalStore.getServerUrl(ctx)
            val encTag = URLEncoder.encode(normTag, "UTF-8")
            val url = "${serverUrl.trimEnd('/')}/api/douban?type=$type&tag=$encTag&pageStart=$pageStart&pageSize=$pageSize"
            val json = JSONObject(httpGet(url))
            return@withContext parseDoubanItemsArray(json.optJSONArray("items"), type == "tv")
        }

        val encTag = URLEncoder.encode(normTag, "UTF-8")
        val target = "https://movie.douban.com/j/search_subjects?type=$type&tag=$encTag&sort=recommend&page_limit=$pageSize&page_start=$pageStart"
        val json = JSONObject(httpGet(target, mapOf("Referer" to "https://movie.douban.com/")))
        val arr = json.optJSONArray("subjects") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim()
            val cover = normalizeImageUrl(o.optString("cover"))
            if (title.isBlank() || cover.isBlank()) return@mapNotNull null
            val rate = o.optString("rate").trim().let { if (it == "0" || it == "0.0") "" else it }
            DoubanItem(
                id = o.optString("id").ifBlank { "db_$i" },
                title = title,
                cover = cover,
                rating = rate,
                isTv = type == "tv"
            )
        }
    }

    // ==================== 3. 影视热榜（腾爱优芒 + 豆瓣 + 百度，支持分页） ====================

    suspend fun fetchHotList(ctx: Context, listId: String, page: Int = 1): List<DoubanItem> = withContext(Dispatchers.IO) {
        if (page > 1 && !supportsHotListPaging(listId)) return@withContext emptyList()

        if (!LocalStore.isStandaloneMode(ctx)) {
            if (page > 1) return@withContext emptyList()
            val serverUrl = LocalStore.getServerUrl(ctx)
            val encId = URLEncoder.encode(listId, "UTF-8")
            val json = JSONObject(httpGet("${serverUrl.trimEnd('/')}/api/hot-list?id=$encId"))
            return@withContext parseDoubanItemsArray(json.optJSONArray("items"), true)
        }

        val now = System.currentTimeMillis()
        val cacheKey = "$listId:p$page"
        hotListCache[cacheKey]?.let { cached ->
            if (cached.expireAt > now && cached.items.isNotEmpty()) return@withContext cached.items
        }

        val items = when (listId) {
            "tencent_tv" -> fetchTencentHotDirect(listId, "100113", isTv = true, page = page)
            "tencent_movie" -> fetchTencentHotDirect(listId, "100173", isTv = false, page = page)
            "tencent_anime" -> fetchTencentHotDirect(listId, "100119", isTv = true, page = page)
            "iqiyi_tv" -> fetchIqiyiHotDirect(2, isTv = true, page = page)
            "iqiyi_movie" -> fetchIqiyiHotDirect(1, isTv = false, page = page)
            "iqiyi_anime" -> fetchIqiyiHotDirect(4, isTv = true, page = page)
            "youku_tv" -> fetchYoukuHotDirect(listId, "电视剧", isTv = true, page = page)
            "youku_anime" -> fetchYoukuHotDirect(listId, "动漫", isTv = true, page = page)
            "mango_tv" -> fetchMangoHotDirect(2, isTv = true, page = page)
            "mango_variety" -> fetchMangoHotDirect(1, isTv = true, page = page)
            "mango_anime" -> fetchMangoHotDirect(50, isTv = true, page = page)
            "douban_movie_weekly" -> fetchSixtyDoubanWeekly("movie", isTv = false)
            "douban_tv_chinese" -> fetchSixtyDoubanWeekly("tv_chinese", isTv = true)
            "douban_tv_global" -> fetchSixtyDoubanWeekly("tv_global", isTv = true)
            "douban_show_chinese" -> fetchSixtyDoubanWeekly("show_chinese", isTv = true)
            "douban_show_global" -> fetchSixtyDoubanWeekly("show_global", isTv = true)
            "baidu_teleplay" -> fetchSixtyBaiduTeleplay()
            else -> throw IllegalStateException("未知榜单：$listId")
        }

        if (items.isEmpty() && page == 1) throw IllegalStateException("榜单数据为空")
        if (items.isNotEmpty()) {
            hotListCache[cacheKey] = CacheEntry(items, now + HOT_CACHE_TTL_MS)
        }
        items
    }

    private fun fetchTencentHotDirect(listId: String, channelId: String, isTv: Boolean, page: Int): List<DoubanItem> {
        val items = mutableListOf<DoubanItem>()
        val seen = HashSet<String>()
        var pageContext = if (page <= 1) {
            tencentPageContexts.remove(listId)
            JSONObject().put("page_index", "1")
        } else {
            tencentPageContexts[listId] ?: return emptyList()
        }

        // 每次分页拉取 2 个批次（约 30~40 部），兼顾首屏速度与翻页流畅度
        val batches = 2
        for (b in 0 until batches) {
            try {
                val payload = JSONObject().apply {
                    put("page_params", JSONObject().apply {
                        put("channel_id", channelId)
                        put("filter_params", "itype=-1&iarea=-1&iyear=-1&sort=75")
                        put("page_type", "channel_operation")
                        put("page_id", "channel_list_second_page")
                    })
                    put("page_context", pageContext)
                    put("page_bypass_params", JSONObject().apply {
                        put("params", JSONObject().apply {
                            put("caller_id", "3000010")
                            put("data_mode", "default")
                            put("page_id", "channel_list_second_page")
                            put("page_type", "channel_operation")
                            put("platform_id", "2")
                            put("user_mode", "default")
                        })
                        put("scene", "operation")
                        put("app_version", "")
                    })
                }
                val body = httpPostJson(
                    "https://pbaccess.video.qq.com/trpc.universal_backend_service.page_server_rpc.PageServer/GetPageData?video_appid=1000005&vplatform=2",
                    payload,
                    mapOf("Referer" to "https://v.qq.com/")
                )
                val data = JSONObject(body).optJSONObject("data") ?: break
                val mods = data.optJSONArray("module_list_datas") ?: JSONArray()
                for (i in 0 until mods.length()) {
                    val mDatas = mods.optJSONObject(i)?.optJSONArray("module_datas") ?: continue
                    for (j in 0 until mDatas.length()) {
                        val cards = mDatas.optJSONObject(j)
                            ?.optJSONObject("item_data_lists")
                            ?.optJSONArray("item_datas") ?: continue
                        for (k in 0 until cards.length()) {
                            val card = cards.optJSONObject(k) ?: continue
                            val p = card.optJSONObject("item_params") ?: continue
                            val title = p.optString("title").trim()
                            val cover = normalizeImageUrl(
                                p.optString("new_pic_vt").ifBlank { p.optString("new_pic_hz") }
                            )
                            if (title.isBlank() || cover.isBlank() || !seen.add(title)) continue
                            val score = p.optString("opinion_score").trim()
                            val badge = if ((score.toDoubleOrNull() ?: 0.0) > 0.0) score else p.optString("timelong").trim()
                            items.add(
                                DoubanItem(
                                    id = "qq_${p.optString("cid").ifBlank { card.optString("item_id").ifBlank { "${page}_${items.size}" } }}",
                                    title = title,
                                    cover = cover,
                                    rating = badge,
                                    isTv = isTv
                                )
                            )
                        }
                    }
                }
                val nextCtx = data.optJSONObject("next_page_context")
                if (!data.optBoolean("has_next_page", false) || nextCtx == null) {
                    tencentPageContexts.remove(listId)
                    break
                }
                pageContext = nextCtx
                tencentPageContexts[listId] = nextCtx
            } catch (e: Exception) {
                if (b == 0 && page == 1) throw e
                break
            }
        }
        return items
    }

    private fun fetchIqiyiHotDirect(categoryId: Int, isTv: Boolean, page: Int): List<DoubanItem> {
        val items = mutableListOf<DoubanItem>()
        val seen = HashSet<String>()
        val headers = mapOf("Referer" to "https://www.iqiyi.com/")

        if (page <= 1) {
            runCatching {
                val body = httpGet("https://mesh.if.iqiyi.com/portal/pcw/rankList/comSecRankList?category_id=$categoryId", headers)
                val contents = JSONObject(body)
                    .optJSONObject("data")
                    ?.optJSONArray("items")
                    ?.optJSONObject(0)
                    ?.optJSONArray("contents") ?: JSONArray()
                for (i in 0 until contents.length()) {
                    val o = contents.optJSONObject(i) ?: continue
                    val title = o.optString("title").trim()
                    val cover = normalizeImageUrl(o.optString("img"))
                    if (title.isBlank() || cover.isBlank() || !seen.add(title)) continue
                    val heat = o.optString("mainIndex").trim()
                    items.add(
                        DoubanItem(
                            id = "iqiyi_${o.optString("id").ifBlank { o.optString("aid").ifBlank { "$i" } }}",
                            title = title,
                            cover = cover,
                            rating = if (heat.isNotBlank()) "热度$heat" else "",
                            isTv = isTv
                        )
                    )
                }
            }
        }

        runCatching {
            val body = httpGet(
                "https://pcw-api.iqiyi.com/search/recommend/list?channel_id=$categoryId&page_id=$page&ret_num=30&mode=11",
                headers
            )
            val list = JSONObject(body).optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val title = o.optString("name").trim()
                val cover = normalizeImageUrl(o.optString("imageUrl"))
                if (title.isBlank() || cover.isBlank() || !seen.add(title)) continue
                val score = o.optDouble("score", 0.0)
                val latest = o.optInt("latestOrder", 0)
                val total = o.optInt("videoCount", 0)
                val badge = when {
                    score > 0.0 -> score.toString()
                    latest > 0 && total > 0 && latest >= total -> "全${total}集"
                    latest > 0 -> "更新至${latest}集"
                    else -> ""
                }
                items.add(
                    DoubanItem(
                        id = "iqiyi_${o.optString("albumId").ifBlank { "${page}_${items.size}" }}",
                        title = title,
                        cover = cover,
                        rating = badge,
                        isTv = isTv
                    )
                )
            }
        }

        if (items.isEmpty() && page == 1) throw IllegalStateException("爱奇艺热榜获取失败")
        return items
    }

    private fun fetchYoukuHotDirect(listId: String, typeName: String, isTv: Boolean, page: Int): List<DoubanItem> {
        val params = URLEncoder.encode(JSONObject().put("type", typeName).put("sort", "7").toString(), "UTF-8")
        val headers = mapOf("Referer" to "https://www.youku.com/category/show/c_97.html")
        val url = if (page <= 1) {
            youkuSessions.remove(listId)
            "https://www.youku.com/category/data?params=$params&optionRefresh=1&pageNo=1"
        } else {
            val session = youkuSessions[listId] ?: return emptyList()
            val encSess = URLEncoder.encode(session.toString(), "UTF-8")
            "https://www.youku.com/category/data?session=$encSess&params=$params&pageNo=$page"
        }

        val body = httpGet(url, headers)
        val filterData = JSONObject(body).optJSONObject("data")?.optJSONObject("filterData")
        filterData?.optJSONObject("session")?.let { youkuSessions[listId] = it }

        val items = mutableListOf<DoubanItem>()
        val seen = HashSet<String>()
        val arr = filterData?.optJSONArray("listData") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val cover = normalizeImageUrl(o.optString("img"))
            if (title.isBlank() || cover.isBlank() || !seen.add(title)) continue
            items.add(
                DoubanItem(
                    id = "youku_${page}_${items.size}",
                    title = title,
                    cover = cover,
                    rating = o.optString("summary").trim(),
                    isTv = isTv
                )
            )
        }
        return items
    }

    private fun fetchMangoHotDirect(channelId: Int, isTv: Boolean, page: Int): List<DoubanItem> {
        val items = mutableListOf<DoubanItem>()
        val seen = HashSet<String>()
        val headers = mapOf("Referer" to "https://www.mgtv.com/")
        val url = "https://pianku.api.mgtv.com/rider/list/pcweb/v3?allowedRC=1&platform=pcweb&channelId=$channelId&pn=$page&pc=30&hudong=1&_support=10000000&kind=a1&area=a1&year=all&chargeInfo=a1&sort=c2"
        val docs = JSONObject(httpGet(url, headers))
            .optJSONObject("data")
            ?.optJSONArray("hitDocs") ?: JSONArray()
        for (i in 0 until docs.length()) {
            val o = docs.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val cover = normalizeImageUrl(o.optString("img"))
            if (title.isBlank() || cover.isBlank() || !seen.add(title)) continue
            items.add(
                DoubanItem(
                    id = "mango_${o.optString("clipId").ifBlank { "${page}_${items.size}" }}",
                    title = title,
                    cover = cover,
                    rating = o.optString("updateInfo").trim(),
                    isTv = isTv
                )
            )
        }
        if (items.isEmpty() && page == 1) throw IllegalStateException("芒果TV热榜获取失败")
        return items
    }

    private fun fetchSixtyJson(path: String): JSONObject {
        val bases = listOf("https://60s.crystelf.top", "https://60s.viki.moe")
        var lastErr: Exception? = null
        for (base in bases) {
            try {
                return JSONObject(httpGet("$base$path"))
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("榜单接口请求失败")
    }

    private fun fetchSixtyDoubanWeekly(category: String, isTv: Boolean): List<DoubanItem> {
        val arr = fetchSixtyJson("/v2/douban/weekly/$category").optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim()
            val cover = normalizeImageUrl(o.optString("cover").ifBlank { o.optString("cover_proxy") })
            if (title.isBlank() || cover.isBlank()) return@mapNotNull null
            val r = o.optDouble("rating", 0.0)
            DoubanItem(
                id = o.optString("id").ifBlank { "dbw_$i" },
                title = title,
                cover = cover,
                rating = if (r > 0.0) r.toString() else "",
                isTv = isTv
            )
        }
    }

    private fun fetchSixtyBaiduTeleplay(): List<DoubanItem> {
        val arr = fetchSixtyJson("/v2/baidu/teleplay").optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim()
            val cover = normalizeImageUrl(o.optString("cover"))
            if (title.isBlank() || cover.isBlank()) return@mapNotNull null
            DoubanItem(
                id = "baidu_$i",
                title = title,
                cover = cover,
                rating = o.optString("score_desc").trim(),
                isTv = true
            )
        }
    }

    private fun parseDoubanItemsArray(arr: JSONArray?, defaultIsTv: Boolean): List<DoubanItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DoubanItem(
                id = o.optString("id"),
                title = o.optString("title"),
                cover = o.optString("cover"),
                rating = o.optString("rating"),
                isTv = o.optBoolean("isTv", defaultIsTv)
            )
        }
    }

    // ==================== 4. 聚合搜索（15 源并发直连 / 服务端转发） ====================

    suspend fun search(
        ctx: Context,
        keyword: String,
        sources: List<SourceConfig>
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        if (!LocalStore.isStandaloneMode(ctx)) {
            val serverUrl = LocalStore.getServerUrl(ctx)
            val srcArr = JSONArray()
            sources.forEach { srcArr.put(it.toJson()) }
            val body = JSONObject().apply {
                put("wd", keyword)
                put("sources", srcArr)
                put("filterAdult", true)
            }
            val json = JSONObject(httpPostJson("${serverUrl.trimEnd('/')}/api/search", body))
            val arr = json.optJSONArray("list") ?: JSONArray()
            return@withContext (0 until arr.length()).map { i ->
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

        val encKw = URLEncoder.encode(keyword.trim(), "UTF-8")
        val activeSources = sources.filter { !it.isAdult && it.url.isNotBlank() }
        coroutineScope {
            activeSources.map { src ->
                async(Dispatchers.IO) {
                    runCatching {
                        val sep = if (src.url.contains("?")) "&" else "?"
                        val url = "${src.url}${sep}ac=videolist&wd=$encKw"
                        val t0 = System.currentTimeMillis()
                        val body = httpGet(url, timeoutMs = SOURCE_TIMEOUT_MS)
                        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        val arr = JSONObject(body).optJSONArray("list") ?: JSONArray()
                        (0 until arr.length()).mapNotNull { i ->
                            val o = arr.optJSONObject(i) ?: return@mapNotNull null
                            val name = o.optString("vod_name").trim()
                            val vodId = o.optString("vod_id").trim()
                            val typeName = o.optString("type_name").trim()
                            if (name.isBlank() || vodId.isBlank()) return@mapNotNull null
                            if (ADULT_KEYWORDS.any { typeName.contains(it, ignoreCase = true) }) {
                                return@mapNotNull null
                            }
                            SearchResultItem(
                                sourceKey = src.key,
                                sourceName = src.name,
                                vodId = vodId,
                                name = name,
                                pic = normalizeImageUrl(o.optString("vod_pic")),
                                typeName = typeName,
                                year = o.optString("vod_year").trim(),
                                area = o.optString("vod_area").trim(),
                                remarks = o.optString("vod_remarks").trim(),
                                sourceUrl = src.url,
                                latencyMs = elapsed
                            )
                        }
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
                .flatten()
                .sortedBy { if (it.latencyMs >= 0L) it.latencyMs else Long.MAX_VALUE }
        }
    }

    /** 并发测速所有点播源，返回 key -> 延迟(ms)，失败为 -1L */
    suspend fun probeSources(sources: List<SourceConfig>): Map<String, Long> = withContext(Dispatchers.IO) {
        coroutineScope {
            sources.map { src ->
                async(Dispatchers.IO) {
                    val latency = runCatching {
                        val sep = if (src.url.contains("?")) "&" else "?"
                        val t0 = System.currentTimeMillis()
                        httpGet("${src.url}${sep}ac=list&pg=1", timeoutMs = 4_000)
                        (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    }.getOrDefault(-1L)
                    src.key to latency
                }
            }.awaitAll().toMap()
        }
    }

    // ==================== 5. 影片详情与剧集解析（直连 MacCMS / 服务端转发） ====================

    suspend fun fetchDetail(
        ctx: Context,
        vodId: String,
        source: SourceConfig
    ): VideoDetail = withContext(Dispatchers.IO) {
        if (!LocalStore.isStandaloneMode(ctx)) {
            val serverUrl = LocalStore.getServerUrl(ctx)
            val encId = URLEncoder.encode(vodId, "UTF-8")
            val encSource = URLEncoder.encode(source.toJson().toString(), "UTF-8")
            val url = "${serverUrl.trimEnd('/')}/api/detail?id=$encId&source=$encSource"
            val json = JSONObject(httpGet(url))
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
            return@withContext VideoDetail(episodes = episodes, videoInfo = info)
        }

        val encId = URLEncoder.encode(vodId.trim(), "UTF-8")
        val sep = if (source.url.contains("?")) "&" else "?"
        val body = httpGet("${source.url}${sep}ac=detail&ids=$encId", timeoutMs = READ_TIMEOUT_MS)
        val item = JSONObject(body).optJSONArray("list")?.optJSONObject(0)
            ?: throw IllegalStateException("该源未返回影片详情")

        val episodes = parseMacCmsEpisodes(item.optString("vod_play_url"))
        val rawDesc = item.optString("vod_content").ifBlank { item.optString("vod_blurb") }
        val cleanDesc = rawDesc.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

        val info = VideoInfo(
            title = item.optString("vod_name").trim(),
            cover = normalizeImageUrl(item.optString("vod_pic")),
            desc = cleanDesc,
            typeName = item.optString("type_name").trim(),
            year = item.optString("vod_year").trim(),
            area = item.optString("vod_area").trim(),
            director = item.optString("vod_director").trim(),
            actor = item.optString("vod_actor").trim(),
            remarks = item.optString("vod_remarks").trim(),
            sourceKey = source.key,
            sourceName = source.name,
            sourceUrl = source.url
        )
        VideoDetail(episodes = episodes, videoInfo = info)
    }

    /** 解析 MacCMS 标准 vod_play_url（多线路以 $$$ 分隔，优先选择包含 .m3u8 的线路） */
    private fun parseMacCmsEpisodes(playUrl: String): List<String> {
        if (playUrl.isBlank()) return emptyList()
        val groups = playUrl.split("$$$").map { group ->
            group.split("#").mapNotNull { entry ->
                val parts = entry.split("$")
                val candidate = if (parts.size >= 2) parts[1].trim() else parts[0].trim()
                if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) {
                    candidate
                } else null
            }
        }.filter { it.isNotEmpty() }

        if (groups.isEmpty()) return emptyList()
        return groups.firstOrNull { g -> g.any { it.contains(".m3u8", ignoreCase = true) } }
            ?: groups.maxByOrNull { it.size }
            ?: emptyList()
    }
}
