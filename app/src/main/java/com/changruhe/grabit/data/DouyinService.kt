package com.changruhe.grabit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 抖音：纯 HTTP 实现（无需 WebView）。
 * 带 ttwid Cookie 请求移动分享页时，服务端会在 SSR（window._ROUTER_DATA）中直接内嵌 videoInfoRes.item_list。
 */
object DouyinService {
    const val ANDROID_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 17; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36"
    const val REFERER = "https://www.iesdouyin.com/"

    private val idPatterns = listOf(
        Regex("""/(?:share/)?(?:video|note)/([0-9]{15,25})"""),
        Regex("""/(?:videos|notes)/([0-9]{15,25})"""),
        Regex("""modal_id=([0-9]{15,25})"""),
    )
    private val routerRegex = Regex("""window\._ROUTER_DATA\s*=\s*(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    @Volatile
    private var ttwidCookie: String? = null

    private const val IPHONE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
    private const val WINDOWS_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    suspend fun extract(client: OkHttpClient, url: String): ExtractionResult = withContext(Dispatchers.IO) {
        // 访客身份先行：无 ttwid 时短链易被风控跳到验证页导致解析不到作品 ID
        val cookie = ensureTtwid(client)
        val id = resolveId(client, url, cookie)
        // ① APP feed 接口：图集实况（images[].video）数据最全，SSR 分享页不含实况
        for (host in listOf("https://api5-normal-c-hl.amemv.com", "https://aweme.snssdk.com")) {
            for (aid in listOf("6383", "1128")) {
                val data = fetchJson(client, "$host/aweme/v1/feed/?aweme_id=$id&aid=$aid", IPHONE_UA)
                findAwemeItem(data, id)?.let { return@withContext buildResult(it, url) }
            }
        }
        // ② web detail 接口
        fetchJson(
            client, "https://www.douyin.com/aweme/v1/web/aweme/detail/?aweme_id=$id&aid=6383", WINDOWS_UA,
            mapOf("Origin" to "https://open.douyin.com", "Referer" to "https://open.douyin.com/"),
        )?.optJSONObject("aweme_detail")?.let { return@withContext buildResult(it, url) }
        // ③ SSR 分享页兜底
        var item: JSONObject? = null
        for (path in listOf("share/video", "share/note")) {
            val html = fetchSharePage(client, "https://www.iesdouyin.com/$path/$id/", cookie)
            item = parseRouterItem(html)
            if (item != null) break
        }
        val found = item ?: throw GrabError("抖音数据解析失败，请重试或换链接")
        buildResult(found, url)
    }

    private fun fetchJson(client: OkHttpClient, url: String, ua: String, extra: Map<String, String> = emptyMap()): JSONObject? =
        try {
            val builder = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
            extra.forEach { (k, v) -> builder.header(k, v) }
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JSONObject(resp.body?.string() ?: return null)
            }
        } catch (_: Exception) {
            null
        }

    private fun findAwemeItem(data: JSONObject?, id: String): JSONObject? {
        val list = data?.optJSONArray("aweme_list") ?: return null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.str("aweme_id") == id) return item
        }
        return null
    }

    suspend fun resolveId(client: OkHttpClient, url: String, cookie: String? = null): String = withContext(Dispatchers.IO) {
        for (p in idPatterns) {
            p.find(url)?.groupValues?.get(1)?.let { return@withContext it }
        }
        val builder = Request.Builder().url(url)
            .header("User-Agent", ANDROID_MOBILE_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        if (cookie != null) builder.header("Cookie", cookie)
        client.newCall(builder.build()).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            for (p in idPatterns) {
                p.find(finalUrl)?.groupValues?.get(1)?.let { return@withContext it }
            }
            // 兜底：最终 URL 里任意 19 位作品号（路径/查询参数格式变化时）
            Regex("""[?&/]([0-9]{19})(?=[/?&#]|$)""").find(finalUrl)?.groupValues?.get(1)
                ?.let { return@withContext it }
            // 再兜底：页面 JS 里的作品 id
            val body = resp.body?.string() ?: ""
            Regex("""\"aweme_id\"\s*:\s*\"([0-9]{15,25})\"""").find(body)?.groupValues?.get(1)
                ?.let { return@withContext it }
            Regex("""[?&](?:modal_id|item_id|item_ids)=([0-9]{15,25})""").find(body)?.groupValues?.get(1)
                ?.let { return@withContext it }
        }
        throw GrabError("无法从链接中解析抖音作品 ID")
    }

    /** 注册访客身份拿 ttwid（进程内缓存） */
    private suspend fun ensureTtwid(client: OkHttpClient): String = withContext(Dispatchers.IO) {
        ttwidCookie?.let { return@withContext it }
        val payload = """{"region":"cn","aid":1768,"needFid":false,"service":"www.ixigua.com","migrate_info":{"ticket":"","source":"node"},"cbUrlProtocol":"https","union":true}"""
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("https://ttwid.bytedance.com/ttwid/union/register/")
            .header("User-Agent", ANDROID_MOBILE_UA)
            .post(payload)
            .build()
        val cookie = client.newCall(request).execute().use { resp ->
            resp.headers("Set-Cookie").firstOrNull { it.startsWith("ttwid=", ignoreCase = true) }
                ?.substringBefore(";")
        } ?: throw GrabError("抖音访客授权失败，请重试")
        ttwidCookie = cookie
        cookie
    }

    private fun fetchSharePage(client: OkHttpClient, url: String, cookie: String): String {
        val request = Request.Builder().url(url)
            .header("User-Agent", ANDROID_MOBILE_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Cookie", cookie)
            .build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw GrabError("抖音分享页打开失败（${resp.code}）")
            resp.body?.string() ?: ""
        }
    }

    /** 从 SSR 的 _ROUTER_DATA 中取出作品对象（视频页 / 图集页结构一致） */
    fun parseRouterItem(html: String): JSONObject? {
        val match = routerRegex.find(html) ?: return null
        return try {
            val root = JSONObject(match.groupValues[1].trim().trimEnd(';').replace("undefined", "null"))
            val loader = root.optJSONObject("loaderData") ?: return null
            for (key in loader.keys()) {
                val page = loader.optJSONObject(key) ?: continue
                val info = page.optJSONObject("videoInfoRes") ?: page.optJSONObject("noteInfoRes") ?: continue
                info.optJSONArray("item_list")?.optJSONObject(0)?.let { return it }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun gearScore(gear: String, bitrate: Int): Int {
        var height = 0
        for (part in gear.split("_")) {
            val n = part.toIntOrNull() ?: continue
            if (n in 240..4320) { height = n; break }
        }
        var score = height * 100
        if (gear.contains("normal")) score += 50
        if (gear.contains("low") || gear.contains("lower")) score -= 30
        if (gear.contains("adapt")) score -= 10
        if (bitrate > 0) score += minOf(50, bitrate / 400_000)
        return score
    }

    /**
     * 图集实况视频地址（区别于顶层 item.video 的背景音乐）：
     * 来源 image.video / image.video_play_addr / image.video_download_addr，
     * 每源取 play_addr/play_addr_h264/play_addr_lowbr/download_addr 的直链或 uri（uri 走 iesdouyin play 接口），过滤 mp3
     */
    private fun liveVideoUrls(img: JSONObject): List<String> {
        val video = img.optJSONObject("video")
            ?: img.optJSONObject("video_play_addr")?.let { JSONObject().put("play_addr", it) }
            ?: img.optJSONObject("video_download_addr")?.let { JSONObject().put("download_addr", it) }
            ?: return emptyList()
        val out = mutableListOf<String>()
        for (key in listOf("play_addr", "play_addr_h264", "play_addr_lowbr", "download_addr")) {
            val addr = video.optJSONObject(key) ?: continue
            addr.strings("url_list").forEach { u ->
                if (u.isNotEmpty() && !u.lowercase().contains(".mp3")) out += u.replace("playwm", "play")
            }
            if (out.isEmpty()) {
                val uri = addr.str("uri")
                if (!uri.isNullOrEmpty() && !uri.startsWith("http") && !uri.lowercase().contains("mp3")) {
                    out += douyinPlayUrl(uri)
                }
            }
        }
        if (out.isEmpty()) {
            val vid = video.str("vid")
            if (!vid.isNullOrEmpty() && !vid.lowercase().contains("mp3")) {
                out += if (vid.startsWith("http")) vid else douyinPlayUrl(vid)
            }
        }
        return out.distinct()
    }

    private fun douyinPlayUrl(videoId: String) =
        "https://www.iesdouyin.com/aweme/v1/play/?video_id=$videoId&ratio=1080p&line=0&is_play_url=1&watermark=0&source=PackSourceEnum_PUBLISH"

    fun buildResult(detail: JSONObject, link: String): ExtractionResult {
        val desc = detail.str("desc") ?: ""
        val author = detail.optJSONObject("author")?.str("nickname") ?: detail.optJSONObject("author")?.str("nick_name")
        val images = detail.objects("images")
        val video = detail.optJSONObject("video")
        val items = mutableListOf<MediaItem>()

        if (images.isNotEmpty()) {
            // 图集：SSR 不含实况视频信息，按图片保存（注意 item.video 是背景音乐，不可当视频）
            android.util.Log.i("GrabItAutotest", "DY-IMG-KEYS ${images.firstOrNull()?.keys()?.asSequence()?.toList()}")
            for (img in images) {
                var urls = img.strings("url_list")
                urls.firstOrNull { it.contains("heic") || it.contains("jpeg") || it.contains("jpg") }
                    ?.let { preferred -> urls = listOf(preferred) + urls.filter { it != preferred } }
                val imageURL = urls.firstOrNull() ?: continue
                val liveVideo = liveVideoUrls(img)
                items += MediaItem(
                    kind = if (liveVideo.isNotEmpty()) MediaKind.LIVE else MediaKind.IMAGE,
                    previewUrl = imageURL,
                    imageUrl = imageURL,
                    videoUrls = liveVideo,
                    width = img.intOr("width").takeIf { it > 0 },
                    height = img.intOr("height").takeIf { it > 0 },
                    referer = REFERER,
                )
            }
        } else if (video != null) {
            val playAddr = video.optJSONObject("play_addr")
            val uri = playAddr?.str("uri") ?: ""
            val candidates = mutableListOf<String>()
            // 无水印 play 接口，按清晰度从高到低尝试（video_id 取自 play_addr.uri）
            if (uri.isNotEmpty() && !uri.startsWith("http")) {
                for (ratio in listOf("1080p", "720p", "540p")) {
                    candidates += "https://aweme.snssdk.com/aweme/v1/play/?line=0&ratio=$ratio&video_id=$uri"
                }
            }
            val gears = mutableListOf<Pair<Int, List<String>>>()
            for (br in video.objects("bit_rate")) {
                val urls = br.optJSONObject("play_addr")?.strings("url_list").orEmpty()
                if (urls.isNotEmpty()) gears += gearScore(br.str("gear_name") ?: "", br.intOr("bitrate")) to urls
            }
            for ((_, urls) in gears.sortedByDescending { it.first }) candidates.addAll(urls)
            playAddr?.strings("url_list")?.let { candidates.addAll(it) }
            val list = candidates.map { it.replace("playwm", "play") }.distinct()
            if (list.isEmpty()) throw GrabError("抖音视频地址缺失")
            val coverURL = video.optJSONObject("cover")?.strings("url_list")?.firstOrNull()
                ?: video.optJSONObject("origin_cover")?.strings("url_list")?.firstOrNull()
                ?: video.optJSONObject("dynamic_cover")?.strings("url_list")?.firstOrNull()
            items += MediaItem(
                kind = MediaKind.VIDEO,
                previewUrl = coverURL,
                videoUrls = list,
                width = video.intOr("width").takeIf { it > 0 },
                height = video.intOr("height").takeIf { it > 0 },
                referer = REFERER,
            )
        }

        return ExtractionResult(
            platform = Platform.DOUYIN,
            title = desc.ifEmpty { "抖音作品" }.take(40),
            author = author,
            coverUrl = items.firstOrNull()?.previewUrl,
            items = items,
            link = link,
        )
    }
}
