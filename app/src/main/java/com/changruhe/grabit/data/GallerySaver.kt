package com.changruhe.grabit.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/** 相册写入（MediaStore，无需存储权限） */
object GallerySaver {
    private const val VIDEO_DIR = "Movies/取片"
    private const val IMAGE_DIR = "Pictures/取片"

    fun saveVideo(context: Context, file: File): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${UUID.randomUUID()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, VIDEO_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return insertAndCopy(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values, file)
    }

    fun saveImage(context: Context, file: File): Uri {
        val jpeg = MotionPhoto.ensureJpeg(file, File(file.parentFile, "${UUID.randomUUID()}.jpg"))
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${UUID.randomUUID()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, IMAGE_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = insertAndCopy(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values, jpeg)
        if (jpeg != file) CacheManager.remove(jpeg)
        return uri
    }

    /**
     * Live Photo 等价实现：生成 Motion Photo（JPEG 尾部内嵌 MP4 + XMP 声明）。
     * 失败时降级为图片 + 视频分别保存，保证内容不丢。
     */
    fun saveLivePhoto(context: Context, still: File, video: File, forceVideoFrame: Boolean = false): List<Uri> {
        val dir = still.parentFile ?: context.cacheDir
        var stillFile: File = still
        var videoFile: File = video
        val temporaries = mutableListOf<File>()
        try {
            MotionPhoto.ensureJpeg(still, File(dir, "${UUID.randomUUID()}.jpg")).let {
                if (it != still) temporaries += it
                stillFile = it
            }
            MotionPhoto.trimIfLong(video, File(dir, "${UUID.randomUUID()}.mp4")).let {
                if (it != video) temporaries += it
                videoFile = it
            }
            if (forceVideoFrame || MotionPhoto.stillTooSmall(stillFile, videoFile)) {
                val frame = MotionPhoto.extractFrame(videoFile, File(dir, "${UUID.randomUUID()}.jpg"))
                if (frame != null) {
                    temporaries += frame
                    stillFile = frame
                }
            }
            val motionFile = MotionPhoto.build(stillFile, videoFile, File(dir, "${UUID.randomUUID()}.jpg"))
            temporaries += motionFile
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${UUID.randomUUID()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, IMAGE_DIR)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return listOf(insertAndCopy(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values, motionFile))
        } catch (e: Exception) {
            val uris = mutableListOf<Uri>()
            runCatching { uris += saveImage(context, stillFile) }
            runCatching { uris += saveVideo(context, videoFile) }
            if (uris.isEmpty()) throw GrabError("Live Photo 保存失败：${e.message}")
            return uris
        } finally {
            temporaries.forEach { CacheManager.remove(it) }
        }
    }

    private fun insertAndCopy(context: Context, collection: Uri, values: ContentValues, file: File): Uri {
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: throw GrabError("相册写入失败（无法创建条目）")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: throw GrabError("相册写入失败（无法打开输出流）")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw if (e is GrabError) e else GrabError("相册写入失败：${e.message}")
        }
    }
}

/** Motion Photo（动态照片）工具：JPEG 内嵌 MP4 + XMP 元数据 */
object MotionPhoto {
    private const val XMP_NS = "http://ns.adobe.com/xap/1.0/"

    fun ensureJpeg(input: File, output: File): File {
        val ext = input.extension.lowercase()
        if (ext == "jpg" || ext == "jpeg") return input
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(input.path, bounds)
        if (bounds.outWidth <= 0) throw GrabError("图片格式无法识别（$ext）")
        var sample = 1
        while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeFile(input.path, opts) ?: throw GrabError("图片解码失败")
        output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        return output
    }

    private fun videoSize(video: File): Pair<Int, Int> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            w to h
        } finally {
            r.release()
        }
    }

    fun stillTooSmall(still: File, video: File): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(still.path, bounds)
        val (vw, vh) = videoSize(video)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return true
        if (vw <= 0 || vh <= 0) return false
        return bounds.outWidth < vw * 0.7 || bounds.outHeight < vh * 0.7
    }

    fun extractFrame(video: File, output: File): File? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            val frame = r.getFrameAtTime(100_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            output.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            frame.recycle()
            output
        } catch (_: Exception) {
            null
        } finally {
            r.release()
        }
    }

    /** 超过 3 秒的视频裁剪为前 3 秒（流拷贝，不重编码） */
    fun trimIfLong(input: File, output: File, maxSeconds: Double = 3.0): File {
        val r = MediaMetadataRetriever()
        val durationMs = try {
            r.setDataSource(input.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            r.release()
        }
        if (durationMs <= (maxSeconds * 1000).toLong()) return input
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(input.path)
            muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = HashMap<Int, Int>()
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackMap[i] = muxer.addTrack(format)
                }
            }
            muxer.start()
            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val maxUs = (maxSeconds * 1_000_000).toLong()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val timeUs = extractor.sampleTime
                if (timeUs > maxUs) break
                val outTrack = trackMap[extractor.sampleTrackIndex]
                if (outTrack != null) {
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = timeUs
                    info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    muxer.writeSampleData(outTrack, buffer, info)
                }
                extractor.advance()
            }
            muxer.stop()
            output
        } catch (e: Exception) {
            output.delete()
            input
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /** 视频首帧 PTS（微信/原生相册都校验 MotionPhotoPresentationTimestampUs 为真实值） */
    private fun firstPresentationTimestampUs(mp4: File): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(mp4.path)
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    extractor.selectTrack(i)
                    val buffer = ByteBuffer.allocate(1024 * 1024)
                    val info = MediaCodec.BufferInfo()
                    if (extractor.readSampleData(buffer, 0) >= 0) return extractor.sampleTime
                    return 0
                }
            }
            0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun videoDurationUs(mp4: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(mp4.path)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * XMP 三套标记全写，跨厂商识别：
     * - GCamera v2（MotionPhotoVersion + Container）= Google/三星/OPPO 相册
     * - v1 MicroVideo（Offset 从文件尾算）= 小米系
     * - OpCamera 专有字段 = OPPO 系（含 OPPO 版微信，缺这些不识别为 Live Photo）
     */
    private fun xmpFor(ptsUs: Long, durationUs: Long, mp4Length: Int): ByteArray {
        val xmp = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.4.0">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="$ptsUs" GCamera:MicroVideo="1" GCamera:MicroVideoOffset="$mp4Length" OpCamera:MotionPhotoPrimaryPresentationTimestampUs="$ptsUs" OpCamera:MotionPhotoOwner="oplus" OpCamera:OLivePhotoVersion="2" OpCamera:VideoLength="$durationUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
     <rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$mp4Length"/></rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
        return xmp.toByteArray()
    }

    private fun segment(xmp: ByteArray): ByteArray {
        val nsHeader = XMP_NS.toByteArray() + byteArrayOf(0)
        val length = 2 + nsHeader.size + xmp.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE1.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(nsHeader, 0, out, 4, nsHeader.size)
        System.arraycopy(xmp, 0, out, 4 + nsHeader.size, xmp.size)
        return out
    }

    fun build(jpeg: File, mp4: File, output: File): File {
        val jpegBytes = jpeg.readBytes()
        require(jpegBytes.size > 4 && jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte()) { "不是有效的 JPEG" }
        val mp4Bytes = mp4.readBytes()
        // 小米 SDK 明确警告 PTS 传 0 不能保证相册正常播放；视频流从 0 起时取 0.1s（与实况封面帧一致）
        var pts = firstPresentationTimestampUs(mp4)
        if (pts <= 0) {
            val dur = videoDurationUs(mp4)
            pts = if (dur > 200_000) 100_000 else maxOf(1, dur / 2)
        }
        // Primary Length 规范写 0，XMP 尺寸与 JPEG 长度无关，一次成型
        val seg = segment(xmpFor(pts, videoDurationUs(mp4), mp4Bytes.size))
        output.outputStream().use { out ->
            out.write(jpegBytes, 0, 2)
            out.write(seg)
            out.write(jpegBytes, 2, jpegBytes.size - 2)
            out.write(mp4Bytes)
        }
        return output
    }
}
