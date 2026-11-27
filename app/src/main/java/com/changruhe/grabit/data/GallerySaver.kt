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
     * Live Photo 等价实现：生成 Motion Photo（JPEG 尾部内嵌 MP4 + 元数据声明）。
     * 结构按小红书 App 官方下载件逐字节克隆（OPPO 相册/微信/小米全通），内容用无水印素材。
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

/**
 * Motion Photo（动态照片）工具：JPEG 内嵌 MP4。
 * 元数据结构按小红书 App 官方下载件逐字节克隆（真机实证：OPPO 相册/微信/小米微信全通）：
 * EXIF(宽高+UserComment oplus_*) + XMP(GCamera v2 + OpCamera owner=xhs) + MPF(单 Primary 条目)，
 * 视频=普通 MP4（无需音轨/lpex）。
 */
object MotionPhoto {
    private const val XMP_NS = "http://ns.adobe.com/xap/1.0/"
    private const val USER_COMMENT = "oplus_8388608"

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

    /**
     * 重封装为标准 MP4（超 3 秒裁剪）：始终重封装而非透传——
     * CDN 原始流会让 OPPO 媒体库解析失败（o_video_size=NULL），重封装后才能通过扫描器判定
     */
    /** 超过 3 秒的视频裁剪为前 3 秒（流拷贝）；≤3 秒透传原始流（OPPO 解析器认 CDN 原始流，重封装反而失败） */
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

    /** 与小红书 App 下载件一致的 XMP（owner=xhs，Primary 无 Length，无 MicroVideo，无 xpacket） */
    private fun xmpSegment(mp4Length: Int): ByteArray {
        val xmp = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.0-jc003\"> <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"> <rdf:Description rdf:about=\"\" xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" xmlns:OpCamera=\"http://ns.oplus.com/photos/1.0/camera/\" xmlns:Container=\"http://ns.google.com/photos/1.0/container/\" xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\" GCamera:MotionPhoto=\"1\" GCamera:MotionPhotoVersion=\"1\" GCamera:MotionPhotoPresentationTimestampUs=\"0\" OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\" OpCamera:MotionPhotoOwner=\"xhs\" OpCamera:OLivePhotoVersion=\"2\" OpCamera:VideoLength=\"$mp4Length\"> <Container:Directory> <rdf:Seq> <rdf:li rdf:parseType=\"Resource\"> <Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/> </rdf:li> <rdf:li rdf:parseType=\"Resource\"> <Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"$mp4Length\"/> </rdf:li> </rdf:Seq> </Container:Directory> </rdf:Description> </rdf:RDF> </x:xmpmeta> "
        return xmp.toByteArray(Charsets.UTF_8)
    }

    private fun xmpSegmentWrap(xmp: ByteArray): ByteArray {
        val nsHeader = XMP_NS.toByteArray() + byteArrayOf(0)
        val length = 2 + nsHeader.size + xmp.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE1.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(nsHeader, 0, out, 4, nsHeader.size)
        System.arraycopy(xmp, 0, out, 4 + nsHeader.size, xmp.size)
        return out
    }

    /**
     * 极简 EXIF APP1（与小红书下载件同构）：
     * IFD0{ImageWidth, ImageLength, ExifIFDPtr, Orientation=0} + ExifIFD{UserComment=oplus_8388608, Flash=0}
     */
    private fun exifSegment(width: Int, height: Int): ByteArray {
        val tiff = ByteArray(106)
        tiff[0] = 'M'.code.toByte(); tiff[1] = 'M'.code.toByte()
        tiff[2] = 0; tiff[3] = 42
        putU32(tiff, 4, 8)           // IFD0 偏移
        putU16(tiff, 8, 4)           // 4 个条目
        var p = 10
        putU16(tiff, p, 0x0100); putU16(tiff, p + 2, 4); putU32(tiff, p + 4, 1); putU32(tiff, p + 8, width)
        p += 12
        putU16(tiff, p, 0x0101); putU16(tiff, p + 2, 4); putU32(tiff, p + 4, 1); putU32(tiff, p + 8, height)
        p += 12
        putU16(tiff, p, 0x8769); putU16(tiff, p + 2, 4); putU32(tiff, p + 4, 1); putU32(tiff, p + 8, 62)
        p += 12
        putU16(tiff, p, 0x0112); putU16(tiff, p + 2, 3); putU32(tiff, p + 4, 1); putU16(tiff, p + 8, 0)
        p += 12
        putU32(tiff, p, 0)           // next IFD = 0（p = 58）
        putU16(tiff, 62, 2)          // ExifIFD 条目数
        putU16(tiff, 64, 0x9286); putU16(tiff, 66, 2); putU32(tiff, 68, 14); putU32(tiff, 72, 92)
        putU16(tiff, 76, 0x9208); putU16(tiff, 78, 3); putU32(tiff, 80, 1); putU16(tiff, 84, 0)
        putU32(tiff, 88, 0)
        val uc = USER_COMMENT.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(uc, 0, tiff, 92, uc.size)
        val length = 6 + tiff.size
        val out = ByteArray(4 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE1.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy("Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1), 0, out, 4, 6)
        System.arraycopy(tiff, 0, out, 10, tiff.size)
        return out
    }

    /** 从 JPEG 字节解析 SOF0/SOF2 的宽高 */
    private fun jpegDims(bytes: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) { i++; continue }
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                val h = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 6].toInt() and 0xFF)
                val w = ((bytes[i + 7].toInt() and 0xFF) shl 8) or (bytes[i + 8].toInt() and 0xFF)
                if (w > 0 && h > 0) return w to h
            }
            if (marker == 0xD8 || marker == 0x01) { i += 2; continue }
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (len < 2) return null
            i += 2 + len
        }
        return null
    }

    /** MPF 多图索引（与小红书下载件同构，段总长 72 字节）：版本 0100 + 单 Primary 条目 */
    private fun mpfSegment(jpegPartLength: Int): ByteArray {
        val t = ByteArray(66)
        t[0] = 'M'.code.toByte(); t[1] = 'M'.code.toByte()
        t[2] = 0; t[3] = 42
        putU32(t, 4, 8)
        putU16(t, 8, 3)
        // B000 MPFVersion "0100"（值内联）
        putU16(t, 10, 0xB000); putU16(t, 12, 7); putU32(t, 14, 4)
        t[18] = '0'.code.toByte(); t[19] = '1'.code.toByte()
        t[20] = '0'.code.toByte(); t[21] = '0'.code.toByte()
        // B001 NumberOfImages = 1
        putU16(t, 22, 0xB001); putU16(t, 24, 4); putU32(t, 26, 1); putU32(t, 30, 1)
        // B002 MPEntry，值在 TIFF 偏移 50
        putU16(t, 34, 0xB002); putU16(t, 36, 7); putU32(t, 38, 16); putU32(t, 42, 50)
        putU32(t, 46, 0)             // next IFD = 0
        // MPEntry @50：attrs、size、dataOffset、dependent×2
        putU32(t, 50, 0x00000003)
        putU32(t, 54, jpegPartLength)
        putU32(t, 58, 0)
        putU16(t, 62, 0); putU16(t, 64, 0)
        val payload = "MPF\u0000".toByteArray(Charsets.ISO_8859_1) + t
        val length = 2 + payload.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE2.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 8) and 0xFF).toByte(); b[off + 1] = (v and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 24) and 0xFF).toByte()
        b[off + 1] = ((v shr 16) and 0xFF).toByte()
        b[off + 2] = ((v shr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    fun build(jpeg: File, mp4: File, output: File): File {
        val jpegBytes = jpeg.readBytes()
        require(jpegBytes.size > 4 && jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte()) { "不是有效的 JPEG" }
        val mp4Bytes = mp4.readBytes()
        val (w, h) = jpegDims(jpegBytes) ?: (0 to 0)
        val exifSeg = exifSegment(w, h)
        val xmpSeg = xmpSegmentWrap(xmpSegment(mp4Bytes.size))
        val mpfSeg = mpfSegment(jpegBytes.size + exifSeg.size + xmpSeg.size + 74) // MPF 段总长 74
        // 段序与小红书下载件一致：SOI + EXIF + XMP + APP0 + MPF + 其余 + MP4
        var insertAt = 2
        if (jpegBytes.size > 6 && jpegBytes[2] == 0xFF.toByte() && jpegBytes[3] == 0xE0.toByte()) {
            val app0Len = ((jpegBytes[4].toInt() and 0xFF) shl 8) or (jpegBytes[5].toInt() and 0xFF)
            insertAt = 4 + app0Len
        }
        output.outputStream().use { out ->
            out.write(jpegBytes, 0, 2)
            out.write(exifSeg)
            out.write(xmpSeg)
            out.write(jpegBytes, 2, insertAt - 2)
            out.write(mpfSeg)
            out.write(jpegBytes, insertAt, jpegBytes.size - insertAt)
            out.write(mp4Bytes)
        }
        return output
    }
}
