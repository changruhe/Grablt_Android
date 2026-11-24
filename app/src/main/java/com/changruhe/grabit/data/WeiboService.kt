package com.changruhe.grabit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

object WeiboService {
    const val MOBILE_UA = XhsService.MOBILE_UA
    const val REFERER = "https://m.weibo.cn/"

    private val bidPatterns = listOf(
        Regex("""/status(?:es)?/([0-9A-Za-z]+)"""),
        Regex("""/detail/([0-9A-Za-z]+)"""),
        Regex("""weibo\.com/[0-9]+/([0-9A-Za-z]+)"""),
    )

    suspend fun extract(client: OkHttpClient, url: String): ExtractionResult = withContext(Dispatchers.IO) {
        val bid = resolveBid(client, url)
        val cookies = visitorCookies(client)
        val request = Request.Builder()
            .url("https://m.weibo.cn/statuses/show?id=$bid")
            .header("User-Agent", MOBILE_UA)
            .header("Referer", REFERER)
            .header("Cookie", cookies)
            .header("X-Requested-With", "XMLHttpRequest")
            .build()
        val body = client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw GrabError("微博接口返回异常")
            resp.body?.string() ?: throw GrabError("微博接口返回异常")
        }
        val obj = JSONObject(body)
        if (obj.optInt("ok") != 1) throw GrabError("微博内容获取失败（可能需要登录或链接失效）")
        val status = digStatus(obj) ?: throw GrabError("微博内容获取失败（可能需要登录或链接失效）")
        buildResult(status, url)
    }

    fun digStatus(obj: JSONObject): JSONObject? {
        val d = obj.optJSONObject("data") ?: return null
        d.optJSONObject("data")?.let { return it }
        if (d.has("text") || d.has("pics") || d.has("page_info")) return d
        return null
    }

    private fun capture(pattern: Regex, text: String): String? = pattern.find(text)?.groupValues?.get(1)

    suspend fun resolveBid(client: OkHttpClient, url: String): String {
        for (p in bidPatterns) {
            capture(p, url)?.let { return it }
        }
        val request = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        client.newCall(request).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            for (p in bidPatterns) {
                capture(p, finalUrl)?.let { return it }
            }
        }
        throw GrabError("无法从链接解析微博内容 ID")
    }

    private suspend fun visitorCookies(client: OkHttpClient): String = withContext(Dispatchers.IO) {
        val payload = "c=android+3&gc=&cb=gen_callback&fp=%7B%7D"
            .toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val genRequest = Request.Builder()
            .url("https://passport.weibo.com/visitor/genvisitor")
            .header("User-Agent", MOBILE_UA)
            .post(payload)
            .build()
        val s1 = client.newCall(genRequest).execute().use { it.body?.string() ?: "" }
        val tid = capture(Regex(""""tid":"([^"]+)""""), s1) ?: throw GrabError("微博访客授权失败")
        val incRequest = Request.Builder()
            .url("https://passport.weibo.com/visitor/visitor?a=incarnate&t=$tid&w=2&c=095&gc=&cb=cross_domain&from=weibo&_rand=0.42")
            .header("User-Agent", MOBILE_UA)
            .build()
        val s2 = client.newCall(incRequest).execute().use { it.body?.string() ?: "" }
        val sub = capture(Regex(""""sub":"([^"]+)""""), s2) ?: throw GrabError("微博访客授权失败")
        val subp = capture(Regex(""""subp":"([^"]+)""""), s2) ?: ""
        "SUB=$sub; SUBP=$subp; mweibo_bff=1"
    }

    fun buildResult(status: JSONObject, link: String): ExtractionResult {
        val title = stripHtml(status.str("text") ?: "").trim()
        val author = status.optJSONObject("user")?.str("screen_name")
        val pics = status.objects("pics")
        val pageInfo = status.optJSONObject("page_info") ?: JSONObject()
        val items = mutableListOf<MediaItem>()

        val mediaInfo = pageInfo.optJSONObject("media_info")
        if (mediaInfo != null &&
            (mediaInfo.has("stream_url") || mediaInfo.has("stream_url_hd") || mediaInfo.has("playback_list"))
        ) {
            val candidates = mutableListOf<String>()
            val labeled = mutableListOf<Pair<Int, String>>()
            for (entry in mediaInfo.objects("playback_list")) {
                val playInfo = entry.optJSONObject("play_info") ?: continue
                val u = playInfo.str("url") ?: continue
                val label = playInfo.str("label") ?: ""
                val rank = when {
                    label.contains("1080") -> 4
                    label.contains("720") -> 3
                    label.contains("hd") -> 2
                    else -> 1
                }
                labeled += rank to u
            }
            candidates.addAll(labeled.sortedByDescending { it.first }.map { it.second })
            mediaInfo.str("stream_url_hd")?.let { candidates.add(it) }
            mediaInfo.str("stream_url")?.let { candidates.add(it) }
            if (candidates.isNotEmpty()) {
                val cover = pageInfo.optJSONObject("page_pic")?.str("url")
                items += MediaItem(kind = MediaKind.VIDEO, previewUrl = cover, videoUrls = candidates, referer = REFERER)
            }
        }

        if (items.isEmpty()) {
            for (pic in pics) {
                val imageURL = pic.optJSONObject("large")?.str("url") ?: pic.str("url") ?: continue
                var liveURLs: List<String> = emptyList()
                pic.optJSONObject("video")?.let { video ->
                    video.str("url")?.takeIf { it.isNotEmpty() }?.let { liveURLs = listOf(it) }
                    video.optJSONObject("play_info")?.str("url")?.takeIf { it.isNotEmpty() }?.let { liveURLs = listOf(it) }
                }
                items += MediaItem(
                    kind = if (liveURLs.isEmpty()) MediaKind.IMAGE else MediaKind.LIVE,
                    previewUrl = imageURL,
                    imageUrl = imageURL,
                    videoUrls = liveURLs,
                    referer = REFERER,
                )
            }
        }

        return ExtractionResult(
            platform = Platform.WEIBO,
            title = title.ifEmpty { "微博内容" }.take(40),
            author = author,
            coverUrl = items.firstOrNull()?.previewUrl,
            items = items,
            link = link,
        )
    }

    private fun stripHtml(html: String): String = html.replace(Regex("<[^>]+>"), "")
}
