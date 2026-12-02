package com.changruhe.grabit

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.changruhe.grabit.data.CacheManager
import com.changruhe.grabit.data.MediaProbe
import com.changruhe.grabit.data.DouyinService
import com.changruhe.grabit.data.Downloader
import com.changruhe.grabit.data.ExtractionResult
import com.changruhe.grabit.data.GrabError
import com.changruhe.grabit.data.GallerySaver
import com.changruhe.grabit.data.ItemState
import com.changruhe.grabit.data.LinkParser
import com.changruhe.grabit.data.LoginStore
import com.changruhe.grabit.data.MediaItem
import com.changruhe.grabit.data.MediaKind
import com.changruhe.grabit.data.Platform
import com.changruhe.grabit.data.KuaishouService
import com.changruhe.grabit.data.WeiboService
import com.changruhe.grabit.data.XhsService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class GrabViewModel(application: Application) : AndroidViewModel(application) {
    companion object { private const val TAG = "GrabItAutotest" }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    val cache = CacheManager(application)

    var text by mutableStateOf("")
    var results by mutableStateOf<List<ExtractionResult>>(emptyList())
        private set
    var isExtracting by mutableStateOf(false)
        private set
    var statusMessage by mutableStateOf<String?>(null)
        private set
    var errorMessage by mutableStateOf<String?>(null)

    private var autotestMode = false
    private val saveJobs = mutableMapOf<String, Job>()

    fun extractAndSave() {
        if (isExtracting) return
        val parsed = LinkParser.parse(text) ?: run {
            errorMessage = "没有识别到小红书、抖音或微博链接，请把分享文案粘贴进来"
            return
        }
        val (url, platform) = parsed
        isExtracting = true
        errorMessage = null
        statusMessage = "正在解析 ${platform.label} 链接…"
        viewModelScope.launch {
            try {
                val result = when (platform) {
                    Platform.XHS -> XhsService.extract(client, url, LoginStore.cookies(getApplication()))
                    Platform.DOUYIN -> DouyinService.extract(client, url)
                    Platform.WEIBO -> WeiboService.extract(client, url)
                    Platform.KUAISHOU -> KuaishouService.extract(client, url)
                }
                results = listOf(result) + results
                statusMessage = "解析成功：${result.items.size} 个素材"
                saveAll(result)
            } catch (e: Exception) {
                errorMessage = e.message ?: "未知错误"
                statusMessage = null
                if (autotestMode) Log.i(TAG, "AUTOTEST-EXTRACT-ERROR: ${e.message}")
            } finally {
                isExtracting = false
            }
        }
    }

    fun saveAll(result: ExtractionResult) {
        val job = viewModelScope.launch {
            for (item in result.items) {
                if (item.state is ItemState.Waiting || item.state is ItemState.Failed) {
                    downloadAndSave(result.id, item.id)
                }
            }
            announceAutotest()
        }
        saveJobs[result.id] = job
    }

    fun retry(resultId: String, itemId: String) {
        viewModelScope.launch {
            downloadAndSave(resultId, itemId)
            announceAutotest()
        }
    }

    fun removeResult(id: String) {
        saveJobs.remove(id)?.cancel()
        results = results.filterNot { it.id == id }
        if (results.isEmpty()) statusMessage = null
    }

    fun clearResults() {
        saveJobs.values.forEach { it.cancel() }
        saveJobs.clear()
        results = emptyList()
        statusMessage = null
    }

    fun updateItem(resultId: String, itemId: String, transform: (MediaItem) -> MediaItem) {
        results = results.map { r ->
            if (r.id != resultId) r
            else r.copy(items = r.items.map { if (it.id == itemId) transform(it) else it })
        }
    }

    fun isFailed(state: ItemState) = state is ItemState.Failed

    private suspend fun downloadAndSave(resultId: String, itemId: String) {
        val item = results.firstOrNull { it.id == resultId }?.items?.firstOrNull { it.id == itemId } ?: return
        val context = getApplication<Application>()
        fun progress(p: Float) {
            viewModelScope.launch { updateItem(resultId, itemId) { it.copy(state = ItemState.Downloading(p)) } }
        }
        try {
            val xhsCookie = if (item.referer?.contains("xiaohongshu") == true) LoginStore.cookies(context) else null
            val ksCookie = if (item.referer?.contains("kuaishou") == true) LoginStore.cookies(context) else null
            if (item.kind == MediaKind.LIVE) {
                updateItem(resultId, itemId) { it.copy(state = ItemState.Downloading(0f)) }
                val imageURL = item.imageUrl ?: throw GrabError("Live Photo 缺少图片")
                val still = Downloader.download(
                    client = client, cache = cache, candidates = listOf(imageURL),
                    referer = item.referer, kind = MediaKind.IMAGE, cookie = xhsCookie,
                    onProgress = {},
                )
                updateItem(resultId, itemId) { it.copy(liveStill = still) }
                val video = Downloader.download(
                    client = client, cache = cache, candidates = item.videoUrls,
                    referer = item.referer, kind = MediaKind.VIDEO, cookie = ksCookie,
                    onProgress = { p -> progress(p) },
                )
                MediaProbe.videoSize(video)?.let { (w, h) ->
                    updateItem(resultId, itemId) { it.copy(width = w, height = h) }
                }
                updateItem(resultId, itemId) { it.copy(state = ItemState.Saving, localFile = video) }
                // 桌面版 nd_dft 图源干净且与笔记封面一致，直接用原图；只有回退到带水印 h5 图源时才用视频首帧
                val forceVideoFrame = item.referer?.contains("xiaohongshu") == true && item.imageUrl?.contains("nd_dft") != true
                GallerySaver.saveLivePhoto(context, still, video, forceVideoFrame = forceVideoFrame, hdr = item.hdr)
                updateItem(resultId, itemId) { it.copy(state = ItemState.Saved, localFile = null, liveStill = null) }
                CacheManager.remove(still)
                CacheManager.remove(video)
            } else {
                updateItem(resultId, itemId) { it.copy(state = ItemState.Downloading(0f)) }
                val urls = if (item.kind == MediaKind.VIDEO) item.videoUrls else listOfNotNull(item.imageUrl)
                val dlCookie = if (item.referer?.contains("xiaohongshu") == true) xhsCookie else if (item.referer?.contains("kuaishou") == true) ksCookie else null
                val file = Downloader.download(
                    client = client, cache = cache, candidates = urls,
                    referer = item.referer, kind = item.kind, cookie = dlCookie,
                    onProgress = { p -> progress(p) },
                )
                val dims = if (item.kind == MediaKind.VIDEO) MediaProbe.videoSize(file) else MediaProbe.imageSize(file)
                dims?.let { (w, h) ->
                    updateItem(resultId, itemId) { it.copy(width = w, height = h) }
                }
                updateItem(resultId, itemId) { it.copy(state = ItemState.Saving, localFile = file) }
                if (item.kind == MediaKind.VIDEO) GallerySaver.saveVideo(context, file) else GallerySaver.saveImage(context, file, hdr = item.hdr)
                updateItem(resultId, itemId) { it.copy(state = ItemState.Saved, localFile = null) }
                CacheManager.remove(file)
            }
        } catch (e: Exception) {
            val message = e.message ?: "保存失败"
            updateItem(resultId, itemId) { it.copy(state = ItemState.Failed(message)) }
            if (autotestMode) Log.i(TAG, "AUTOTEST-ITEM-ERROR [${item.kind.label}]: $message")
        }
    }

    private fun announceAutotest() {
        if (!autotestMode) return
        val all = results.flatMap { it.items }
        val saved = all.count { it.state is ItemState.Saved }
        val failed = all.count { it.state is ItemState.Failed }
        Log.i(TAG, "AUTOTEST-STATUS saved=$saved failed=$failed total=${all.count()}")
    }

    fun runAutotest(links: List<String>) {
        if (links.isEmpty()) return
        autotestMode = true
        Log.i(TAG, "AUTOTEST-START links=${links.size}")
        viewModelScope.launch {
            for (link in links) {
                val prior = results.size
                text = link
                while (isExtracting) delay(500)
                extractAndSave()
                val insertDeadline = System.currentTimeMillis() + 60_000
                while (results.size <= prior && System.currentTimeMillis() < insertDeadline) delay(500)
                val result = results.firstOrNull()
                if (result != null) {
                    val settleDeadline = System.currentTimeMillis() + 300_000
                    while (System.currentTimeMillis() < settleDeadline &&
                        results.firstOrNull { it.id == result.id }?.items?.any { it.state.isActive } == true
                    ) delay(1000)
                }
            }
            Log.i(TAG, "AUTOTEST-FINISHED")
        }
    }
}
