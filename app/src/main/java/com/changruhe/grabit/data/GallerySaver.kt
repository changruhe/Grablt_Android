package com.changruhe.grabit.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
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

    fun saveImage(context: Context, file: File, hdr: Boolean = false): Uri {
        val jpeg = if (hdr) {
            // HDR 笔记：转 UltraHDR（增益图 JPEG），相册原生 HDR 显示
            val out = File(file.parentFile, "${UUID.randomUUID()}.jpg")
            out.writeBytes(PseudoHdr.convertFile(file))
            out
        } else {
            MotionPhoto.ensureJpeg(file, File(file.parentFile, "${UUID.randomUUID()}.jpg"))
        }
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
    fun saveLivePhoto(
        context: Context,
        still: File,
        video: File,
        forceVideoFrame: Boolean = false,
        hdr: Boolean = false,
    ): List<Uri> {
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
            // 小红书实况视频无音轨，补静音 AAC（OPPO 系实况判定要求完整音视频结构）
            MotionPhoto.ensureAudioTrack(videoFile, File(dir, "${UUID.randomUUID()}.mp4"), MotionPhoto.videoDurationUs(videoFile)).let {
                if (it != videoFile) temporaries += it
                videoFile = it
            }
            if (forceVideoFrame || MotionPhoto.stillTooSmall(stillFile, videoFile)) {
                val frame = MotionPhoto.extractFrame(videoFile, File(dir, "${UUID.randomUUID()}.jpg"))
                if (frame != null) {
                    temporaries += frame
                    stillFile = frame
                }
            }
            val motionFile = if (hdr) {
                // HDR 实况：静图转 UltraHDR（含增益图），合成时带上增益图 JPEG
                val ultra = File(dir, "${UUID.randomUUID()}.uhdr.jpg")
                ultra.writeBytes(PseudoHdr.convertFile(stillFile))
                MotionPhoto.buildUltraHdrMotion(ultra, videoFile, File(dir, "${UUID.randomUUID()}.jpg"))
            } else {
                MotionPhoto.build(stillFile, videoFile, File(dir, "${UUID.randomUUID()}.jpg"))
            }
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

    /** 视频轨道真实时长（MediaMetadataRetriever 对带 edit list 的流会报大，优先用轨道格式） */
    fun videoDurationUs(mp4: File): Long {
        val extractor = MediaExtractor()
        val trackDuration = try {
            extractor.setDataSource(mp4.path)
            (0 until extractor.trackCount).firstNotNullOfOrNull { i ->
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true && f.containsKey(MediaFormat.KEY_DURATION)) {
                    f.getLong(MediaFormat.KEY_DURATION)
                } else null
            } ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { extractor.release() }
        }
        if (trackDuration > 0) return trackDuration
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
     * - OpCamera 专有字段 = OPPO 系（含 OPPO 版微信）。VideoLength 是**视频字节长度**（从文件尾定位视频），
     *   不是时长——写错会导致 OPPO 相册按 OpCamera 路径定位视频失败、不再识别为实况
     */
    private fun xmpFor(ptsUs: Long, mp4Length: Int): ByteArray {
        val xmp = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.4.0">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:OpCamera="http://ns.oplus.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="$ptsUs" GCamera:MicroVideo="1" GCamera:MicroVideoOffset="$mp4Length" OpCamera:MotionPhotoPrimaryPresentationTimestampUs="$ptsUs" OpCamera:MotionPhotoOwner="oplus" OpCamera:OLivePhotoVersion="2" OpCamera:VideoLength="$mp4Length">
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

    /**
     * XMP 三套标记 + ISO21496 + lpex + 静音音轨。不嵌 EXIF：
     * OPPO 媒体库的 o_is_live_photo 标记只授给 OPPO 相机真实拍摄的文件（校验 MakerNote 拍摄参数，
     * 中性化值也过不了），第三方合成文件拿不到该标记，OPPO 版微信因此不提供实况开关（生态限制）。
     * 嵌入他人 EXIF 会导致时间地点等元数据张冠李戴，已否决。
     */
    fun build(jpeg: File, mp4: File, output: File): File {
        val jpegBytes = jpeg.readBytes()
        require(jpegBytes.size > 4 && jpegBytes[0] == 0xFF.toByte() && jpegBytes[1] == 0xD8.toByte()) { "不是有效的 JPEG" }
        // 小米 SDK 明确警告 PTS 传 0 不能保证相册正常播放；视频流从 0 起时取 0.1s（与实况封面帧一致）
        var pts = firstPresentationTimestampUs(mp4)
        if (pts <= 0) {
            val dur = videoDurationUs(mp4)
            pts = if (dur > 200_000) 100_000 else maxOf(1, dur / 2)
        }
        // OPPO 实况核心：moov 内注入 lpex(LivePhotoExtension) 盒，OPPO 版微信等私有适配读它判定实况
        val mp4Bytes = injectLpex(mp4.readBytes(), pts, runCatching { videoSize(mp4) }.getOrDefault(0 to 0))
        val xmpSeg = segment(xmpFor(pts, mp4Bytes.size))
        val isoSeg = app2Segment(ISO_21496_PAYLOAD.toByteArray())
        // 原始 JPEG 里跳过 SOI；若紧跟 JFIF APP0 则保持其在最前的标准顺序
        var insertAt = 2
        if (jpegBytes.size > 6 && jpegBytes[2] == 0xFF.toByte() && jpegBytes[3] == 0xE0.toByte()) {
            val app0Len = ((jpegBytes[4].toInt() and 0xFF) shl 8) or (jpegBytes[5].toInt() and 0xFF)
            insertAt = 4 + app0Len
        }
        output.outputStream().use { out ->
            out.write(jpegBytes, 0, insertAt)
            out.write(xmpSeg)
            out.write(isoSeg)
            out.write(jpegBytes, insertAt, jpegBytes.size - insertAt)
            out.write(mp4Bytes)
        }
        return output
    }

    /**
     * HDR 实况合成：静图已是 UltraHDR（含增益图），在其 XMP 上合并实况标记
     * （GCamera MotionPhoto/MicroVideo 系列属性 + OpCamera + Container MotionPhoto 条目），
     * 视频追加在增益图之后。布局与 OPPO 原生 HDR 实况一致：主图 / 增益图 / 实况视频。
     */
    fun buildUltraHdrMotion(ultraHdrStill: File, video: File, output: File): File {
        val ultra = ultraHdrStill.readBytes()
        val videoBytes = video.readBytes()
        val vlen = videoBytes.size
        val ns = (" xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" " +
            "xmlns:OpCamera=\"http://ns.oplus.com/photos/1.0/camera/\"").toByteArray(Charsets.ISO_8859_1)
        val attrs = (" GCamera:MotionPhoto=\"1\" GCamera:MotionPhotoVersion=\"1\" " +
            "GCamera:MotionPhotoPresentationTimestampUs=\"0\" " +
            "GCamera:MicroVideo=\"1\" GCamera:MicroVideoOffset=\"$vlen\" " +
            "OpCamera:MotionPhotoPrimaryPresentationTimestampUs=\"0\" " +
            "OpCamera:MotionPhotoOwner=\"xhs\" OpCamera:OLivePhotoVersion=\"2\" " +
            "OpCamera:VideoLength=\"$vlen\"").toByteArray(Charsets.ISO_8859_1)
        val li = ("<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Mime=\"video/mp4\" " +
            "Item:Semantic=\"MotionPhoto\" Item:Length=\"$vlen\"/></rdf:li>").toByteArray(Charsets.ISO_8859_1)

        // 定位 XMP 段（PseudoHdr 布局：SOI+APP0+XMP，扫 APP1 找 adobe 命名空间）
        var xmpSegAt = -1
        var scan0 = 2
        while (scan0 + 4 <= ultra.size) {
            if (ultra[scan0] != 0xFF.toByte()) break
            val m0 = ultra[scan0 + 1].toInt() and 0xFF
            if (m0 == 0xD9 || m0 == 0xDA) break
            val l0 = ((ultra[scan0 + 2].toInt() and 0xFF) shl 8) or (ultra[scan0 + 3].toInt() and 0xFF)
            if (m0 == 0xE1 && l0 > 31 && String(ultra, scan0 + 4, 28, Charsets.ISO_8859_1) == "http://ns.adobe.com/xap/1.0/") {
                xmpSegAt = scan0
                break
            }
            scan0 += 2 + l0
        }
        require(xmpSegAt >= 0) { "UltraHDR 静图缺少 XMP" }
        val xmpLen = ((ultra[xmpSegAt + 2].toInt() and 0xFF) shl 8) or (ultra[xmpSegAt + 3].toInt() and 0xFF)
        val xmpStart = xmpSegAt + 4 + 29   // marker+len+ns
        val xmpEnd = xmpSegAt + 2 + xmpLen
        val xmpLenPos = xmpSegAt + 2

        // 插入点 1：hdrgm:Version 属性之后（rdf:Description 属性区，追加命名空间与实况标记）
        val verAnchor = "hdrgm:Version=\"1.0\"".toByteArray(Charsets.ISO_8859_1)
        val verPos = indexOfBytes(ultra, verAnchor, xmpStart, xmpEnd)
        require(verPos > 0) { "XMP 缺少 hdrgm:Version" }
        val attrsAt = verPos + verAnchor.size
        // 插入点 2：GainMap 条目的 </rdf:li> 之后
        val gmAnchor = "Item:Semantic=\"GainMap\"".toByteArray(Charsets.ISO_8859_1)
        val gmPos = indexOfBytes(ultra, gmAnchor, xmpStart, xmpEnd)
        require(gmPos > 0) { "XMP 缺少 GainMap 条目" }
        val liEnd = indexOfBytes(ultra, "</rdf:li>".toByteArray(Charsets.ISO_8859_1), gmPos, xmpEnd)
        require(liEnd > 0) { "XMP 缺少条目结束" }
        val liEndAbs = liEnd + "</rdf:li>".length

        val inserted = ns.size + attrs.size + li.size
        // XMP 段长度字段 +inserted；MPF 的主图 size 与增益图 offset 均 +inserted（XMP 在它们之前）
        val out = ByteArrayOutputStream(ultra.size + inserted + vlen)
        // 先拷贝并修正 XMP 长度
        val head = ultra.copyOfRange(0, xmpStart)
        val newXmpLen = xmpLen + inserted
        head[xmpLenPos] = ((newXmpLen shr 8) and 0xFF).toByte()
        head[xmpLenPos + 1] = (newXmpLen and 0xFF).toByte()
        out.write(head, 0, head.size)
        out.write(ultra, xmpStart, attrsAt - xmpStart)
        out.write(ns, 0, ns.size)
        out.write(attrs, 0, attrs.size)
        out.write(ultra, attrsAt, liEndAbs - attrsAt)
        out.write(li, 0, li.size)
        // 其余部分：修正 MPF（主图 size + 偏移）
        val rest = ultra.copyOfRange(liEndAbs, ultra.size)
        patchMpf(rest, inserted)
        out.write(rest, 0, rest.size)
        out.write(videoBytes, 0, videoBytes.size)
        output.outputStream().use { it.write(out.toByteArray()) }
        return output
    }

    /** MPF 里主图 size 与增益图 offset 都要加上插入的字节数 */
    private fun patchMpf(rest: ByteArray, delta: Int) {
        var off = 0
        while (off + 4 <= rest.size) {
            if (rest[off] != 0xFF.toByte()) break
            val m = rest[off + 1].toInt() and 0xFF
            if (m == 0xD9 || m == 0xDA) break
            val len = ((rest[off + 2].toInt() and 0xFF) shl 8) or (rest[off + 3].toInt() and 0xFF)
            if (m == 0xE2 && off + 4 + 4 <= rest.size && rest[off + 4] == 'M'.code.toByte() && rest[off + 5] == 'P'.code.toByte()) {
                // TIFF 头在 off+8；主图 size @+54，增益图 offset @+74
                fun add32(pos: Int) {
                    val v = getU32(rest, pos) + delta
                    rest[pos] = ((v shr 24) and 0xFF).toByte(); rest[pos + 1] = ((v shr 16) and 0xFF).toByte()
                    rest[pos + 2] = ((v shr 8) and 0xFF).toByte(); rest[pos + 3] = (v and 0xFF).toByte()
                }
                add32(off + 8 + 54)
                add32(off + 8 + 74)
                return
            }
            off += 2 + len
        }
    }

    private fun indexOfBytes(data: ByteArray, needle: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i + needle.size <= to) {
            var ok = true
            for (k in needle.indices) if (data[i + k] != needle[k]) { ok = false; break }
            if (ok) return i
            i++
        }
        return -1
    }

    private const val ISO_21496_PAYLOAD = "urn:iso:std:iso:ts:21496:-1\u0000\u0000\u0000\u0000\u0000"

    private fun app2Segment(payload: ByteArray): ByteArray {
        val length = 2 + payload.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE2.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 24) and 0xFF).toByte()
        b[off + 1] = ((v shr 16) and 0xFF).toByte()
        b[off + 2] = ((v shr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun getU32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun boxType(b: ByteArray, off: Int): String =
        String(b, off + 4, 4, Charsets.ISO_8859_1)

    /**
     * 向 moov 末尾注入 lpex 盒（OPPO LivePhotoExtension JSON，原生实况视频必带）。
     * 插入点在 mdat 之前，需把 moov 内所有 stco/co64 块偏移加上 lpex 长度，否则视频数据定位失效。
     */
    fun injectLpex(mp4: ByteArray, coverFramePts: Long, videoSize: Pair<Int, Int>): ByteArray {
        if (mp4.size < 16) return mp4
        val json = "LivePhotoExtension{\"coverFramePts\":$coverFramePts,\"desc\":\"OppoMotionVideoExt\"," +
            "\"eisCropFactor\":[1.0,1.0],\"frameInterpolationInfo\":[$coverFramePts],\"matrixCount\":0," +
            "\"photoCropFactor\":0.0,\"photoCropRect\":[0,0,0,0],\"photoEisCropFactor\":[1.0,1.0]," +
            "\"photoEisMatrix\":[1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0],\"subVideoScaleFactor\":1.0," +
            "\"version\":1,\"videoOrientation\":0,\"videoSize\":[${videoSize.first},${videoSize.second}]}"
        val payload = json.toByteArray(Charsets.ISO_8859_1)
        val lpex = ByteArray(8 + payload.size)
        putU32(lpex, 0, lpex.size)
        lpex[4] = 'l'.code.toByte(); lpex[5] = 'p'.code.toByte()
        lpex[6] = 'e'.code.toByte(); lpex[7] = 'x'.code.toByte()
        System.arraycopy(payload, 0, lpex, 8, payload.size)

        var off = 0
        while (off + 8 <= mp4.size) {
            val size = getU32(mp4, off)
            if (size < 8 || off + size > mp4.size) return mp4
            if (boxType(mp4, off) == "moov") {
                val moovEnd = off + size
                val out = ByteArray(mp4.size + lpex.size)
                System.arraycopy(mp4, 0, out, 0, moovEnd)
                System.arraycopy(lpex, 0, out, moovEnd, lpex.size)
                System.arraycopy(mp4, moovEnd, out, moovEnd + lpex.size, mp4.size - moovEnd)
                putU32(out, off, size + lpex.size)
                patchChunkOffsets(out, off + 8, moovEnd, lpex.size)
                return out
            }
            off += size
        }
        return mp4
    }

    private val CONTAINER_BOXES = setOf("trak", "mdia", "minf", "stbl", "edts")

    private fun patchChunkOffsets(buf: ByteArray, start: Int, end: Int, delta: Int) {
        var off = start
        while (off + 8 <= end) {
            val size = getU32(buf, off)
            if (size < 8 || off + size > end) return
            when (val type = boxType(buf, off)) {
                "stco" -> {
                    // 布局：size(4) type(4) version/flags(4) entryCount(4) entries(4×n)
                    val n = getU32(buf, off + 12)
                    for (i in 0 until n) {
                        val p = off + 16 + i * 4
                        putU32(buf, p, getU32(buf, p) + delta)
                    }
                }
                "co64" -> {
                    val n = getU32(buf, off + 12)
                    for (i in 0 until n) {
                        val p = off + 16 + i * 8
                        var v = 0L
                        for (k in 0 until 8) v = (v shl 8) or (buf[p + k].toLong() and 0xFF)
                        v += delta
                        for (k in 7 downTo 0) { buf[p + k] = (v and 0xFF).toByte(); v = v shr 8 }
                    }
                }
                else -> if (type in CONTAINER_BOXES) patchChunkOffsets(buf, off + 8, off + size, delta)
            }
            off += size
        }
    }

    private fun hasAudioTrack(video: File): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(video.path)
            (0 until extractor.trackCount).any {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * 源视频无音轨时补一条静音 AAC 重新封装（OPPO 原生实况视频均带音轨，完整音视频结构是 OPPO 系判定项）。
     * 失败时返回原文件，不阻断保存。
     */
    fun ensureAudioTrack(input: File, output: File, durationUs: Long): File {
        if (durationUs <= 0 || hasAudioTrack(input)) return input
        val silence = encodeSilenceAac(durationUs) ?: return input
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(input.path)
            muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var outTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    extractor.selectTrack(i)
                    outTrack = muxer.addTrack(extractor.getTrackFormat(i))
                    break
                }
            }
            require(outTrack >= 0) { "无视频轨" }
            val audioTrack = muxer.addTrack(silence.first)
            muxer.start()
            val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            for ((data, pts) in silence.second) {
                buffer.clear()
                buffer.put(data)
                buffer.flip()
                info.offset = 0
                info.size = data.size
                info.presentationTimeUs = pts
                info.flags = 0
                muxer.writeSampleData(audioTrack, buffer, info)
            }
            muxer.stop()
            output
        } catch (_: Throwable) {
            output.delete()
            input
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /** 用 MediaCodec 编码 durationUs 时长的静音为 AAC，返回 (输出格式, 采样列表) */
    private fun encodeSilenceAac(durationUs: Long): Pair<MediaFormat, List<Pair<ByteArray, Long>>>? {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44_100, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = try { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) } catch (_: Throwable) { return null }
        return try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val samples = mutableListOf<Pair<ByteArray, Long>>()
            var outFormat: MediaFormat? = null
            val sampleRate = 44_100
            val bytesPerBuffer = 2048
            val totalFrames = (sampleRate.toLong() * durationUs / 1_000_000).toInt()
            var framesFed = 0
            var inputDone = false
            var inputPts = 0L
            var idle = 0
            val info = MediaCodec.BufferInfo()
            while (idle < 200) {
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIdx) ?: continue
                        inBuf.clear()
                        val n = minOf(bytesPerBuffer, (totalFrames - framesFed) * 2)
                        if (n <= 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, inputPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            inBuf.put(ByteArray(n))
                            codec.queueInputBuffer(inIdx, 0, n, inputPts, 0)
                            framesFed += n / 2
                            // 16-bit 单声道：n 字节 = n/2 帧，PTS 按帧数推进
                            inputPts += (n / 2).toLong() * 1_000_000 / sampleRate
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    progressed = true
                    outFormat = codec.outputFormat
                } else if (outIdx >= 0) {
                    progressed = true
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val chunk = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.get(chunk)
                        samples += chunk to info.presentationTimeUs
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                idle = if (progressed) 0 else idle + 1
            }
            val f = outFormat ?: return null
            if (samples.isEmpty()) return null
            f to samples
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }
}
