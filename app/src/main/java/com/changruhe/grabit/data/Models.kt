package com.changruhe.grabit.data

import java.io.File
import java.util.UUID

enum class Platform(val label: String) {
    XHS("小红书"), DOUYIN("抖音"), WEIBO("微博"), KUAISHOU("快手");
}

enum class MediaKind(val label: String) {
    VIDEO("视频"), IMAGE("图片"), LIVE("Live Photo");
}

sealed class ItemState {
    data object Waiting : ItemState()
    data class Downloading(val progress: Float) : ItemState()
    data object Saving : ItemState()
    data object Saved : ItemState()
    data class Failed(val message: String) : ItemState()

    val isActive: Boolean
        get() = this is Waiting || this is Downloading || this is Saving
}

data class MediaItem(
    val id: String = UUID.randomUUID().toString(),
    val kind: MediaKind,
    val previewUrl: String? = null,
    val imageUrl: String? = null,
    val videoUrls: List<String> = emptyList(),
    val width: Int? = null,
    val height: Int? = null,
    val referer: String? = null,
    val state: ItemState = ItemState.Waiting,
    val localFile: File? = null,
    val liveStill: File? = null,
    val hdr: Boolean = false,
)

data class ExtractionResult(
    val id: String = UUID.randomUUID().toString(),
    val platform: Platform,
    val title: String,
    val author: String? = null,
    val coverUrl: String? = null,
    val items: List<MediaItem>,
    val link: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val kindSummary: String
        get() {
            val counts = items.groupingBy { it.kind }.eachCount()
            val parts = listOfNotNull(
                counts[MediaKind.VIDEO]?.let { "$it 视频" },
                counts[MediaKind.IMAGE]?.let { "$it 图片" },
                counts[MediaKind.LIVE]?.let { "$it Live" },
            )
            return parts.joinToString(" · ")
        }

    val isComplete: Boolean
        get() = items.isNotEmpty() && items.none { it.state.isActive }
}

class GrabError(message: String) : Exception(message)
