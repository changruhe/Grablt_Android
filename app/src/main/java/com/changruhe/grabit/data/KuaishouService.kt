package com.changruhe.grabit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 快手：分享页 SSR 的 window.INIT_STATE 中内嵌 photo 节点
 * （manifest.adaptationSet[].representation[] 含全部清晰度直链）。
 */
object KuaishouService {
    const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 27_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.0 Mobile/15E148 Safari/604.1"
    const val REFERER = "https://www.kuaishou.com/"

    private val stateRegex = Regex("""window\.INIT_STATE\s*=\s*(\{.*?\})\s*</script>""", RegexOption.DOT_MATCHES_ALL)

    suspend fun extract(client: OkHttpClient, url: String): ExtractionResult = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        val html = client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw GrabError("快手链接打开失败（${resp.code}）")
            resp.body?.string() ?: ""
        }
        if (!html.contains("INIT_STATE")) throw GrabError("快手页面数据被拦截，换个链接试试")
        val photo = parsePhoto(html) ?: throw GrabError("快手数据解析失败（可能需要登录或链接失效）")
        buildResult(photo, url)
    }

    fun parsePhoto(html: String): JSONObject? {
        val match = stateRegex.find(html) ?: return null
        return try {
            val root = JSONObject(match.groupValues[1].trim().trimEnd(';').replace("undefined", "null"))
            findPhoto(root, 0)
        } catch (_: Exception) {
            null
        }
    }

    private fun findPhoto(node: Any, depth: Int): JSONObject? {
        if (depth > 8) return null
        return when (node) {
            is JSONObject -> {
                if (node.has("photoId") && (node.has("manifest") || node.has("mainMvUrls") || node.has("photoUrl"))) {
                    return node
                }
                for (key in node.keys()) {
                    findPhoto(node.opt(key), depth + 1)?.let { return it }
                }
                null
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findPhoto(node.opt(i), depth + 1)?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    fun buildResult(photo: JSONObject, link: String): ExtractionResult {
        val caption = photo.str("caption") ?: ""
        val title = caption.ifEmpty { "快手作品" }.take(40)
        val author = photo.str("userName")
        val cover = photo.optJSONArray("coverUrls")?.optJSONObject(0)?.str("url")
        val items = mutableListOf<MediaItem>()
        val width = photo.intOr("width").takeIf { it > 0 }
        val height = photo.intOr("height").takeIf { it > 0 }

        val candidates = mutableListOf<String>()
        val manifest = photo.optJSONObject("manifest")
        if (manifest != null) {
            val reps = mutableListOf<Triple<Int, Int, List<String>>>()
            for (set in manifest.objects("adaptationSet")) {
                for (rep in set.objects("representation")) {
                    val urls = mutableListOf<String>()
                    rep.str("url")?.takeIf { it.isNotEmpty() }?.let { urls.add(it) }
                    urls.addAll(rep.strings("backupUrl"))
                    if (urls.isNotEmpty()) {
                        reps += Triple(rep.intOr("width"), rep.intOr("height"), urls)
                    }
                }
            }
            for (rep in reps.sortedByDescending { it.second }) {
                candidates.addAll(rep.third)
            }
        }
        for (mv in photo.objects("mainMvUrls")) {
            mv.str("url")?.let { candidates.add(it) }
        }
        val list = candidates.distinct()

        if (list.isNotEmpty()) {
            items += MediaItem(
                kind = MediaKind.VIDEO,
                previewUrl = cover,
                videoUrls = list,
                width = width,
                height = height,
                referer = REFERER,
            )
        } else {
            val photoUrl = photo.str("photoUrl")
            if (!photoUrl.isNullOrEmpty()) {
                items += MediaItem(
                    kind = MediaKind.IMAGE,
                    previewUrl = photoUrl,
                    imageUrl = photoUrl,
                    referer = REFERER,
                    width = width,
                    height = height,
                )
            }
        }

        return ExtractionResult(
            platform = Platform.KUAISHOU,
            title = title,
            author = author,
            coverUrl = cover,
            items = items,
            link = link,
        )
    }
}
