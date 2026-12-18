package com.changruhe.grabit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import okio.Buffer
import okio.GzipSource

object XhsService {
    const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 27_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.0 Mobile/15E148 Safari/604.1"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val REFERER = "https://www.xiaohongshu.com/"
    private val noteIdRegex = Regex("""/(?:explore|discovery/item|item)/([0-9a-f]{24})""")

    suspend fun extract(client: OkHttpClient, url: String, loginCookies: String? = null): ExtractionResult = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        val (body, finalUrl) = client.newCall(request).execute().use { resp ->
            (resp.body?.string() ?: throw GrabError("小红书链接打开失败")) to resp.request.url.toString()
        }
        // 优先走桌面版页面：WB_DFT 场景是无水印全分辨率图（移动版只有带水印的 h5_1080jpg）
        val noteId = noteIdRegex.find(finalUrl)?.groupValues?.get(1) ?: ""
        val token = Regex("xsec_token=[^&]+").find(finalUrl)?.value
        if (noteId.isNotEmpty() && token != null) {
            val attempts: List<String?> = buildList { add(null); loginCookies?.let { add(it) } }
            for (cookie in attempts) {
                try {
                    fetchDesktopNote(client, noteId, token, cookie)?.let { return@withContext it }
                } catch (_: Exception) {
                }
            }
        }
        if (!body.contains("__INITIAL_STATE__")) throw GrabError("小红书页面数据被拦截，换个链接试试")
        val json = parseState(body) ?: throw GrabError("小红书数据解析失败")
        val note = locateNote(json, noteId) ?: throw GrabError("未能读取笔记内容（可能需要登录或链接失效）")
        buildResult(note, url)
    }

    /** 桌面版 explore 页：noteDetailMap 内嵌 WB_DFT（无水印全分辨率）。部分笔记需登录 Cookie */
    private suspend fun fetchDesktopNote(client: OkHttpClient, noteId: String, token: String, cookie: String?): ExtractionResult? =
        withContext(Dispatchers.IO) {
            val pageUrl = "https://www.xiaohongshu.com/explore/$noteId?$token&xsec_source=pc_feed"
            val builder = Request.Builder().url(pageUrl).header("User-Agent", DESKTOP_UA)
                // 风控按请求头判定：缺 Accept 或单值 gzip 的 Accept-Encoding 都会被 302 到登录页，
                // 导致回退移动版拿到带水印图；浏览器式多值 gzip, deflate 可通过
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Accept-Encoding", "gzip, deflate")
            if (cookie != null) builder.header("Cookie", cookie)
            client.newCall(builder.build()).execute().use { resp ->
                val html = resp.readBodyText()
                val finalUrl = resp.request.url.toString()
                if (finalUrl.contains("/login") || !html.contains("noteDetailMap")) return@withContext null
                val json = parseState(html) ?: return@withContext null
                val note = locateNote(json, noteId) ?: return@withContext null
                buildResult(note, pageUrl)
            }
        }

    /** 手动指定 Accept-Encoding 后 OkHttp 不再透明解压，gzip 响应需自行解压 */
    private fun Response.readBodyText(): String {
        val raw = body ?: return ""
        val bytes = if (header("Content-Encoding")?.equals("gzip", ignoreCase = true) == true) {
            val out = Buffer()
            GzipSource(raw.source()).use { out.writeAll(it) }
            out.readByteArray()
        } else raw.bytes()
        return String(bytes)
    }

    fun parseState(html: String): JSONObject? {
        val marker = "window.__INITIAL_STATE__="
        val start = html.indexOf(marker)
        if (start < 0) return null
        val rest = html.substring(start + marker.length)
        val end = rest.indexOf("</script>")
        if (end < 0) return null
        var raw = rest.substring(0, end).trim().trimEnd(';')
        if (raw.endsWith("undefined")) raw = raw.dropLast("undefined".length) + "null"
        // 桌面页可能内嵌 JS 表达式 new Set([])（noteFeedback.pendingNoteIds），JSON 解析会直接失败，
        // 失败即回退移动版拿到带水印图，必须先归一化为数组
        val noSet = Regex("new Set\\((\\[[^\\]]*\\])\\)").replace(raw.replace("undefined", "null"), "$1")
        for (attempt in listOf(raw, raw.replace("undefined", "null"), noSet)) {
            try {
                return JSONObject(attempt)
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun locateNote(json: JSONObject, noteId: String): JSONObject? {
        val mobileNote = json.optJSONObject("noteData")?.optJSONObject("data")?.optJSONObject("noteData")
        if (mobileNote != null && (mobileNote.has("noteId") || mobileNote.has("imageList") || mobileNote.has("video"))) {
            return mobileNote
        }
        val detailMap = json.optJSONObject("note")?.optJSONObject("noteDetailMap")
        if (detailMap != null) {
            if (noteId.isNotEmpty()) {
                detailMap.optJSONObject(noteId)?.optJSONObject("note")?.let { return it }
            }
            for (key in detailMap.keys()) {
                detailMap.optJSONObject(key)?.optJSONObject("note")?.let { return it }
            }
        }
        return null
    }

    private data class StreamCandidate(
        val w: Int, val h: Int, val bitrate: Int, val isH264: Boolean, val isWeb: Boolean,
        val url: String, val backups: List<String>,
    )

    private fun collectStreams(stream: JSONObject?): List<StreamCandidate> {
        if (stream == null) return emptyList()
        val out = mutableListOf<StreamCandidate>()
        for (codec in stream.keys()) {
            val arr = stream.optJSONArray(codec) ?: continue
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val url = v.str("masterUrl") ?: v.str("master_url") ?: continue
                val desc = v.str("streamDesc") ?: v.str("stream_desc") ?: ""
                out += StreamCandidate(
                    w = v.intOr("width", "masterWidth"),
                    h = v.intOr("height", "masterHeight"),
                    bitrate = v.intOr("avgBitrate", "avg_bitrate"),
                    isH264 = codec == "h264",
                    isWeb = desc.uppercase().contains("WEB"),
                    url = url,
                    backups = v.strings("backupUrls") + v.strings("backup_urls"),
                )
            }
        }
        return out
    }

    /** 实况视频流带 hdrType>0 即为 HDR 实况 */
    private fun hasHdrStream(img: JSONObject): Boolean {
        val stream = img.optJSONObject("stream") ?: return false
        for (codec in stream.keys()) {
            val arr = stream.optJSONArray(codec) ?: continue
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                if ((v.intOr("hdrType").takeIf { it > 0 }) != null) return true
                if ((v.intOr("hdr_type").takeIf { it > 0 }) != null) return true
            }
        }
        return false
    }

    fun buildResult(note: JSONObject, link: String): ExtractionResult {
        val title = note.str("title") ?: note.str("desc")?.take(30) ?: ""
        val author = note.optJSONObject("user")?.str("nickname") ?: note.optJSONObject("user")?.str("nickName")
        // 桌面版数据 cover.url / imageList[].url 为空，必须走 pickImageUrl（infoList）
        val cover = pickImageUrl(note.optJSONObject("cover"))
            ?: note.objects("imageList").firstOrNull()?.let { pickImageUrl(it) }
        val items = mutableListOf<MediaItem>()
        val type = note.str("type") ?: ""
        // HDR 判定：fileId/URL 含 uhdr 路径（UltraHDR 上传）、视频流 hdrType>0（HDR 实况）。
        // 普通 SDR 图文网页渠道无任何 HDR 标识，不做转换。wgth 样式后缀不是 HDR 标识（普通截图笔记也有），勿用。
        val isHdrNote = note.objects("imageList").any { img ->
            val blob = (img.str("fileId") ?: "") + "\n" +
                img.objects("infoList").joinToString("\n") { it.str("url") ?: "" } + "\n" + (img.str("url") ?: "")
            blob.contains("uhdr") || hasHdrStream(img)
        }

        if (type == "video") {
            val video = note.optJSONObject("video")
            if (video != null) {
                val media = video.optJSONObject("media") ?: video
                val best = collectStreams(media.optJSONObject("stream"))
                    .sortedWith(
                        compareByDescending<StreamCandidate> { it.isWeb }
                            .thenByDescending { it.h }
                            .thenByDescending { it.isH264 }
                            .thenByDescending { it.bitrate }
                    ).firstOrNull()
                if (best != null) {
                    val coverImage = video.optJSONObject("image")
                    items += MediaItem(
                        kind = MediaKind.VIDEO,
                        previewUrl = pickImageUrl(coverImage) ?: cover,
                        videoUrls = listOf(best.url) + best.backups,
                        width = best.w.takeIf { it > 0 },
                        height = best.h.takeIf { it > 0 },
                        referer = REFERER,
                    )
                }
            }
        }

        if (items.isEmpty()) {
            val imageList = note.objects("imageList").ifEmpty { note.objects("image_list") }
            for (img in imageList) {
                val live = img.optBoolean("livePhoto", img.optBoolean("live_photo", false))
                var streamVideoUrls: List<String> = emptyList()
                if (live) {
                    streamVideoUrls = collectStreams(img.optJSONObject("stream"))
                        .sortedWith(compareByDescending<StreamCandidate> { it.h }.thenByDescending { it.isH264 })
                        .map { it.url }
                }
                val imageUrl = pickImageUrl(img)
                items += MediaItem(
                    kind = if (live && streamVideoUrls.isNotEmpty()) MediaKind.LIVE else MediaKind.IMAGE,
                    previewUrl = imageUrl,
                    imageUrl = imageUrl,
                    videoUrls = streamVideoUrls,
                    width = img.intOr("width").takeIf { it > 0 },
                    height = img.intOr("height").takeIf { it > 0 },
                    referer = REFERER,
                    hdr = isHdrNote,
                )
            }
        }

        return ExtractionResult(
            platform = Platform.XHS,
            title = title.ifEmpty { "小红书笔记" },
            author = author,
            coverUrl = cover ?: items.firstOrNull()?.previewUrl,
            items = items,
            link = link,
        )
    }

    fun pickImageUrl(dict: JSONObject?): String? {
        if (dict == null) return null
        // H5_PRV 是 240x320 占位图，必须优先取详情场景（1080px）与 url 字段
        val infoList = dict.objects("infoList").ifEmpty { dict.objects("info_list") }
        if (infoList.isNotEmpty()) {
            val detailScenes = listOf("H5_DTL", "WB_DFT", "WB_DTL")
            for (scene in detailScenes) {
                val hit = infoList.firstOrNull {
                    (it.str("imageScene") ?: it.str("image_scene")) == scene
                }
                hit?.str("url")?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            infoList.lastOrNull()?.str("url")?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return dict.str("url") ?: dict.str("urlDefault") ?: dict.str("url_default")
    }
}
