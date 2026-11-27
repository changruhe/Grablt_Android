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
import org.junit.Assert.assertFalse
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
        // 结构按小红书 App 官方下载件逐字节克隆（真机实证 OPPO 相册/微信全通）：
        // 极简 EXIF(UserComment=oplus_*) + XMP(owner=xhs 无 MicroVideo 无 xpacket) + MPF 单 Primary 条目，无 ISO21496
        val jpeg = java.io.File.createTempFile("still", ".jpg")
        // SOI + 标准 JFIF APP0 + EOI（真实静图结构）
        val jfifApp0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00,
            0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00)
        jpeg.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + jfifApp0 +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        val mp4 = java.io.File.createTempFile("video", ".mp4")
        mp4.writeBytes(ByteArray(1234) { it.toByte() })
        val out = java.io.File.createTempFile("motion", ".jpg")
        com.changruhe.grabit.data.MotionPhoto.build(jpeg, mp4, out)
        val data = out.readBytes()
        // 输出 = SOI(2) + EXIF APP1 + XMP APP1 + JFIF APP0 + MPF + JPEG 其余部分 + 完整 MP4
        assertTrue(data.size > mp4.length() + jpeg.length())
        val text = String(data, Charsets.ISO_8859_1)
        // 段序与小红书下载件一致：EXIF → XMP → APP0 → MPF
        val exifIdx = text.indexOf("Exif\u0000\u0000")
        val xmpIdx = text.indexOf("x:xmpmeta")
        val app0Idx = text.indexOf("JFIF")
        val mpfIdx = text.indexOf("MPF\u0000")
        assertTrue(exifIdx in 0 until xmpIdx)
        assertTrue(xmpIdx < app0Idx)
        assertTrue(app0Idx < mpfIdx)
        assertTrue(text.contains("oplus_8388608"))
        assertTrue(text.contains("GCamera:MotionPhoto=\"1\""))
        assertTrue(text.contains("GCamera:MotionPhotoVersion=\"1\""))
        assertTrue(text.contains("GCamera:MotionPhotoPresentationTimestampUs=\"0\""))
        assertTrue(text.contains("OpCamera:MotionPhotoOwner=\"xhs\""))
        assertTrue(text.contains("OpCamera:OLivePhotoVersion=\"2\""))
        assertTrue(text.contains("OpCamera:VideoLength=\"1234\""))
        assertTrue(text.contains("Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>"))
        assertTrue(text.contains("Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"1234\""))
        assertFalse(text.contains("MicroVideo"))
        assertFalse(text.contains("urn:iso:std:iso:ts:21496:-1"))
        // 尾部视频字节原样保留
        for (i in 0 until 1234) {
            org.junit.Assert.assertEquals((i % 256).toByte(), data[data.size - 1234 + i])
        }
    }

    @Test
    fun linkParserHandlesShareText() {
        val xhs = LinkParser.parse("试过了，很棒 https://xhslink.cn/o/3Anu2fstGfe 来【小红书】一探究竟吧！")
        assertEquals(Platform.XHS, xhs?.second)
        assertEquals("https://xhslink.cn/o/3Anu2fstGfe", xhs?.first)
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
