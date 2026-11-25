package com.changruhe.grabit.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** 缓存目录（应用私有 cacheDir/GrabIt），保存成功后自动清理 */
class CacheManager(context: Context) {
    val directory: File = File(context.cacheDir, "GrabIt")

    fun sizeBytes(): Long =
        directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    fun formattedSize(): String {
        val bytes = sizeBytes()
        val mb = bytes / 1048576.0
        return if (mb >= 1) String.format("%.1f MB", mb) else "${bytes / 1024} KB"
    }

    fun clear() {
        directory.deleteRecursively()
    }

    fun newFile(ext: String): File {
        directory.mkdirs()
        return File(directory, "${java.util.UUID.randomUUID()}.$ext")
    }

    companion object {
        fun remove(file: File?) {
            file?.let { runCatching { it.delete() } }
        }
    }
}

object Downloader {
    suspend fun download(
        client: OkHttpClient,
        cache: CacheManager,
        candidates: List<String>,
        referer: String?,
        kind: MediaKind,
        onProgress: (Float) -> Unit,
        cookie: String? = null,
    ): File = withContext(Dispatchers.IO) {
        var lastError: Exception = GrabError("没有可用下载地址")
        for (candidate in candidates) {
            try {
                return@withContext downloadOne(client, cache, candidate, referer, kind, onProgress)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError
    }

    private fun downloadOne(
        client: OkHttpClient,
        cache: CacheManager,
        urlString: String,
        referer: String?,
        kind: MediaKind,
        onProgress: (Float) -> Unit,
    ): File {
        val ua = if (referer.orEmpty().contains("douyin")) DouyinService.ANDROID_MOBILE_UA else XhsService.MOBILE_UA
        val builder = Request.Builder().url(urlString).header("User-Agent", ua)
        if (referer != null) builder.header("Referer", referer)
        val response = client.newCall(builder.build()).execute()
        response.use { resp ->
            if (!resp.isSuccessful) throw GrabError("下载失败（服务器拒绝）")
            val body = resp.body ?: throw GrabError("下载失败（无内容）")
            val contentType = body.contentType()?.toString()?.lowercase() ?: ""
            if (kind == MediaKind.VIDEO && contentType.contains("text/html")) throw GrabError("返回了网页而非视频")
            val expected = body.contentLength()
            val ext = extensionOf(urlString, contentType, kind)
            val target = cache.newFile(ext)
            var received = 0L
            target.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        received += n
                        if (expected > 0) onProgress((received.toDouble() / expected).toFloat().coerceIn(0f, 1f))
                    }
                }
            }
            val minSize = if (kind == MediaKind.VIDEO) 30_000L else 2_000L
            if (received < minSize) {
                target.delete()
                throw GrabError("下载数据不完整（$received 字节）")
            }
            onProgress(1f)
            return target
        }
    }

    private fun extensionOf(urlString: String, contentType: String, kind: MediaKind): String {
        val path = runCatching { java.net.URI(urlString).path }.getOrNull()?.substringAfterLast('.', "")?.lowercase() ?: ""
        val known = listOf("mp4", "jpg", "jpeg", "png", "webp", "heic", "gif", "mov")
        if (path in known) return if (path == "jpeg") "jpg" else path
        return when {
            contentType.contains("mp4") || contentType.contains("quicktime") -> "mp4"
            contentType.contains("webp") -> "webp"
            contentType.contains("png") -> "png"
            contentType.contains("gif") -> "gif"
            contentType.contains("heic") -> "heic"
            else -> if (kind == MediaKind.VIDEO) "mp4" else "jpg"
        }
    }
}
