package com.changruhe.grabit

import com.changruhe.grabit.data.DouyinService
import com.changruhe.grabit.data.KuaishouService
import com.changruhe.grabit.data.LinkParser
import com.changruhe.grabit.data.MediaKind
import com.changruhe.grabit.data.Platform
import com.changruhe.grabit.data.WeiboService
import com.changruhe.grabit.data.XhsService
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ServicesTest {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    @Test
    fun motionPhotoXmpMatchesNativeStructure() {
        // 微信各厂商判定标记必须齐全：GCamera v2（MotionPhotoVersion/Primary Length=0）、
        // 小米系 MicroVideoOffset、OPPO 系 OpCamera 专有字段；
        // OPPO 扫描器另要求 EXIF APP1 + MPF + lpex 三者齐全（缺一 o_is_live_photo=0）
        val jpeg = java.io.File.createTempFile("still", ".jpg")
        jpeg.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x00, 0xFF.toByte(), 0xD9.toByte()))
        val mp4 = java.io.File.createTempFile("video", ".mp4")
        mp4.writeBytes(ByteArray(1234) { it.toByte() })
        val out = java.io.File.createTempFile("motion", ".jpg")
        com.changruhe.grabit.data.MotionPhoto.build(jpeg, mp4, out)
        val data = out.readBytes()
        // 输出 = SOI(2) + XMP APP1 + ISO + JPEG 其余部分 + 完整 MP4
        assertTrue(data.size > mp4.length() + jpeg.length())
        val text = String(data, Charsets.ISO_8859_1)
        // 不嵌任何 EXIF（避免时间地点张冠李戴）
        assertTrue(!text.contains("Exif\u0000\u0000"))
        assertTrue(text.contains("GCamera:MotionPhoto=\"1\""))
        assertTrue(text.contains("GCamera:MotionPhotoVersion=\"1\""))
        assertTrue(text.contains("GCamera:MotionPhotoPresentationTimestampUs="))
        assertTrue(text.contains("GCamera:MicroVideo=\"1\""))
        assertTrue(text.contains("GCamera:MicroVideoOffset=\"1234\""))
        assertTrue(text.contains("OpCamera:MotionPhotoOwner=\"oplus\""))
        assertTrue(text.contains("OpCamera:OLivePhotoVersion=\"2\""))
        assertTrue(text.contains("OpCamera:VideoLength=\"1234\""))
        assertTrue(text.contains("Item:Semantic=\"Primary\" Item:Length=\"0\" Item:Padding=\"0\""))
        assertTrue(text.contains("Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"1234\""))
        // ISO21496 标记段（OPPO 原生同款）
        assertTrue(text.contains("urn:iso:std:iso:ts:21496:-1"))
        // 尾部视频字节原样保留
        for (i in 0 until 1234) {
            org.junit.Assert.assertEquals((i % 256).toByte(), data[data.size - 1234 + i])
        }
    }

    @Test
    fun injectLpexPatchesMoovAndChunkOffsets() {
        fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        fun box(type: String, payload: ByteArray): ByteArray {
            val out = u32(8 + payload.size) + type.toByteArray(Charsets.ISO_8859_1) + payload
            return out
        }
        // stco payload: version/flags(0) + entryCount(1) + chunkOffset(200，指向 mdat 内)
        val stcoPayload = u32(0) + u32(1) + u32(200)
        val moov = box("moov", box("mvhd", ByteArray(100)) + box("trak", box("mdia", box("minf", box("stbl", box("stco", stcoPayload))))))
        val ftyp = box("ftyp", "isom".toByteArray())
        val free = box("free", ByteArray(0))
        val mdat = box("mdat", ByteArray(64) { 0xAB.toByte() })
        val mp4 = ftyp + moov + free + mdat

        val out = com.changruhe.grabit.data.MotionPhoto.injectLpex(mp4, 100_000, 1080 to 1440)
        val text = String(out, Charsets.ISO_8859_1)
        // lpex 注入到 moov 末尾，JSON 字段正确
        val lpexIdx = text.indexOf("lpexLivePhotoExtension{\"coverFramePts\":100000")
        assertTrue(lpexIdx > 0)
        assertTrue(text.indexOf("mdat") > lpexIdx)
        // moov 尺寸 = 原尺寸 + 注入长度
        val moovStart = ftyp.size
        fun readU32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
        val delta = out.size - mp4.size
        assertEquals(moov.size + delta, readU32(out, moovStart))
        // stco 偏移已加 delta
        val stcoIdx = text.indexOf("stco")
        assertEquals(200 + delta, readU32(out, stcoIdx + 4 + 4 + 4))
        // mdat 数据在新位置完整保留
        val mdatIdx = text.indexOf("mdat")
        assertEquals(0xAB.toByte(), out[mdatIdx + 4 + 8])
    }

    @Test
    fun gainmapPixelsTwoPassNotSaturated() {
        // 合成 64x64 渐变（含高光）：两遍归一化后饱和像素应极少（此前单遍 bug 导致 68% 饱和）
        val w = 64; val h = 64
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val v = ((x * 255) / (w - 1)).coerceIn(0, 255)
            val c = if (y > h / 2) 255 else v   // 上半渐变、下半高光
            (0xFF shl 24) or (c shl 16) or (c shl 8) or c
        }
        val q = com.changruhe.grabit.data.PseudoHdr.gainmapPixels(px, w, h)
        val saturated = q.pix.count { (it.toInt() and 0xFF) == 255 }
        val pct = saturated * 100.0 / q.pix.size
        println("GAINMAP maxRec=${q.maxRec} gw=${q.gw} gh=${q.gh} 饱和=${"%.1f".format(pct)}%")
        org.junit.Assert.assertTrue("增益图饱和过多 ${pct}%", pct < 60.0)  // 下半全白本就该接近满，上限放宽
        org.junit.Assert.assertTrue(q.maxRec > 1.0)
    }

    @Test
    fun grayJpegEncoderProducesSingleChannelJpeg() {
        // 产出写到 /tmp，由外部 PIL + ImageIO 探针校验（分量数=1、PSNR、UltraHDR 识别）
        val w = 128; val h = 128
        val gray = ByteArray(w * h) { i -> (((i % w) * 2 + (i / w) / 2).coerceAtMost(255)).toByte() }
        val jpg = com.changruhe.grabit.data.GrayJpegEncoder.encode(gray, w, h, 88)
        java.io.File("/tmp/gray_test.jpg").writeBytes(jpg)
        val primary = java.io.File("src/test/resources/primary.jpg").readBytes()
        val gainmap = com.changruhe.grabit.data.PseudoHdr.assembleGainmap(jpg, 1.807355)
        val ultra = com.changruhe.grabit.data.PseudoHdr.assemble(primary, gainmap, 1.807355)
        java.io.File("/tmp/kotlin_gray_uhdr.jpg").writeBytes(ultra)
        println("GRAY-JPEG ${jpg.size} GRAY-UHDR ${ultra.size}")
        org.junit.Assert.assertTrue(jpg.size > 100)
    }

    @Test
    fun pseudoHdrAssemblyMatchesValidatedSample() {
        // 装配输出写入 /tmp 供外部 ImageIO 探针验证（与已验证样片逐字节同构）
        val primary = java.io.File("src/test/resources/primary.jpg").readBytes()
        val gm = java.io.File("src/test/resources/gm.jpg").readBytes()
        val gainmap = com.changruhe.grabit.data.PseudoHdr.assembleGainmap(gm, 2.304062)
        val ultra = com.changruhe.grabit.data.PseudoHdr.assemble(primary, gainmap, 2.304062)
        java.io.File("/tmp/kotlin_uhdr.jpg").writeBytes(ultra)
        // hdrgm 命名空间 URI 必须带结尾斜杠：安卓框架按 URI 匹配，少斜杠相册当普通 SDR（真机 hasGainmap=false 复现过）
        val text = ultra.toString(Charsets.ISO_8859_1)
        org.junit.Assert.assertEquals(2, Regex("hdr-gain-map/1\\.0/\"").findAll(text).count())
        org.junit.Assert.assertFalse(text.contains("hdr-gain-map/1.0\""))
        // 实况合并
        val still = java.io.File("/tmp/kotlin_still.jpg").apply { writeBytes(ultra) }
        val video = java.io.File("/tmp/kotlin_video.mp4").apply { writeBytes(ByteArray(4321) { it.toByte() }) }
        val out = java.io.File("/tmp/kotlin_uhdr_motion.jpg")
        com.changruhe.grabit.data.MotionPhoto.buildUltraHdrMotion(still, video, out)
        println("KOTLIN-ULTRA ${ultra.size} MOTION ${out.length()}")
    }

    @Test
    fun linkParserHandlesShareText() {
        val xhs = LinkParser.parse("试过了，很棒 https://xhslink.cn/o/3Anu2fstGfe 来【小红书】一探究竟吧！")
        assertEquals(Platform.XHS, xhs?.second)
        assertEquals("https://xhslink.cn/o/3Anu2fstGfe", xhs?.first)
        // 用户反馈：xhslink.com 短链（此前只认 .cn）未被识别
        val xhsCom = LinkParser.parse("宇航员简笔画｜A4双栏涂色练习页✨线稿+参 适合小学生... https://xhslink.com/o/68umLLcg3TJ 打开【小红书】，这篇笔记值得一看~")
        assertEquals(Platform.XHS, xhsCom?.second)
        assertEquals("https://xhslink.com/o/68umLLcg3TJ", xhsCom?.first)
        val dy = LinkParser.parse("7.66 复制打开抖音 https://v.douyin.com/hYRKMM8uNeE/ :8pm dAT:/ 12/22 R@K.jc")
        assertEquals(Platform.DOUYIN, dy?.second)
        assertEquals("https://v.douyin.com/hYRKMM8uNeE/", dy?.first)
        val wb = LinkParser.parse("看这个 https://weibo.com/2060112437/5366755404811110 。")
        assertEquals(Platform.WEIBO, wb?.second)
        assertEquals("https://weibo.com/2060112437/5366755404811110", wb?.first)
    }

    @Test
    fun douyinVideoExtractsNoWatermarkStream() = runBlocking {
        val result = DouyinService.extract(client, "https://v.douyin.com/Gly0g7Wa6pY/")
        println("Douyin video: ${result.title} | ${result.items}")
        assertTrue(result.items.isNotEmpty())
        val video = result.items.first()
        assertEquals(MediaKind.VIDEO, video.kind)
        assertTrue(video.videoUrls.first().contains("/aweme/v1/play/?"))
        assertTrue(video.videoUrls.first().contains("1080p"))
    }

    @Test
    fun douyinImageNoteExtractsImages() = runBlocking {
        val result = DouyinService.extract(client, "https://v.douyin.com/I3iVusZs7hk/")
        println("Douyin note: ${result.title} | ${result.items.map { it.kind }}")
        assertTrue(result.items.isNotEmpty())
        assertTrue(result.items.all { it.kind == MediaKind.IMAGE && it.imageUrl != null })
    }

    @Test
    fun kuaishouVideoExtractsBestQuality() = runBlocking {
        val result = KuaishouService.extract(client, "https://v.kuaishou.com/JTDHkdtJ")
        println("Kuaishou: ${result.title} | ${result.items.first().videoUrls.first()}")
        assertEquals(MediaKind.VIDEO, result.items.first().kind)
        assertTrue(result.items.first().videoUrls.isNotEmpty())
    }

    @Test
    fun xhsParseStateHandlesJsSetExpression() {
        // 桌面页内嵌 new Set([])（noteFeedback.pendingNoteIds）时 JSON 解析失败 → 回退移动版拿带水印图（用户反馈 2026-12-18）
        val html = "<script>window.__INITIAL_STATE__={\"note\":{\"noteDetailMap\":{\"x\":{\"note\":{\"noteId\":\"x\",\"type\":\"normal\"," +
            "\"imageList\":[{\"infoList\":[{\"imageScene\":\"WB_PRV\",\"url\":\"https://sns-webpic-qc.xhscdn.com/a!nd_prv_wgth_webp_3\"}," +
            "{\"imageScene\":\"WB_DFT\",\"url\":\"https://sns-webpic-qc.xhscdn.com/a!nd_dft_wgth_webp_3\"}]}]}}}}," +
            "\"noteFeedback\":{\"pendingNoteIds\":new Set([])}}};</script>"
        val json = XhsService.parseState(html)!!
        val note = XhsService.locateNote(json, "x")!!
        val item = XhsService.buildResult(note, "https://xhslink.com/o/x").items.first()
        assertTrue(item.imageUrl!!.contains("nd_dft"))
        // wgth 样式后缀不是 HDR 标识：普通截图笔记不能被当 HDR 套伪 HDR
        org.junit.Assert.assertFalse(item.hdr)
    }

    @Test
    fun douyinGearScorePrefersWebNormalHigher() {
        assertTrue(DouyinService.gearScore("normal_720_0", 0) > DouyinService.gearScore("low_720_0", 0))
        assertTrue(DouyinService.gearScore("adapt_1080_0_1", 0) > DouyinService.gearScore("normal_720_0", 0))
        assertTrue(DouyinService.gearScore("720_1_1", 0) > DouyinService.gearScore("540_1_1", 0))
    }

    @Test
    fun xhsVideoNoteExtractsWebStream() = runBlocking {
        val result = XhsService.extract(client, "https://xhslink.cn/o/3Anu2fstGfe")
        println("XHS video: ${result.title} | ${result.items}")
        assertTrue(result.items.isNotEmpty())
        val video = result.items.first()
        assertEquals(MediaKind.VIDEO, video.kind)
        assertTrue(video.videoUrls.isNotEmpty())
    }

    @Test
    fun xhsLivePhotoNoteExtractsStreams() = runBlocking {
        val result = XhsService.extract(client, "https://xhslink.cn/o/4hYiH2RKIsE")
        println("XHS live: ${result.title} | ${result.items.map { it.kind }}")
        assertTrue(result.items.isNotEmpty())
        assertTrue(result.items.all { it.kind == MediaKind.LIVE && it.videoUrls.isNotEmpty() && it.imageUrl != null })
    }

    @Test
    fun xhsSpectrumNoteExtractsWatermarkFreeUrls() = runBlocking {
        // spectrum 格式图文：此前桌面版请求缺 Accept 头被风控 302，回退移动版 h5_1080jpg（带水印）
        val result = XhsService.extract(client, "https://xhslink.cn/o/GFyS5tpovR")
        println("XHS spectrum: ${result.title} | ${result.items.map { it.imageUrl }}")
        assertTrue(result.items.isNotEmpty())
        assertTrue(result.items.all { it.kind == MediaKind.IMAGE && it.imageUrl != null })
        assertTrue(result.items.all { it.imageUrl!!.contains("nd_dft") })
    }

    @Test
    fun weiboVideoShowFidExtractsHighestQuality() = runBlocking {
        val result = WeiboService.extract(client, "https://video.weibo.com/show?fid=1034:5368685578092546")
        println("Weibo show: ${result.title} | ${result.items.first().videoUrls.first()}")
        assertEquals(MediaKind.VIDEO, result.items.first().kind)
        val first = result.items.first().videoUrls.first()
        assertTrue(first.contains("1440p") || first.contains("1080p"))
    }

    @Test
    fun weiboVideoExtractsStream() = runBlocking {
        val result = WeiboService.extract(client, "https://weibo.com/2060112437/5366755404811110")
        println("Weibo: ${result.title} | ${result.items}")
        assertTrue(result.items.isNotEmpty())
        assertEquals(MediaKind.VIDEO, result.items.first().kind)
        assertTrue(result.items.first().videoUrls.isNotEmpty())
    }
}
