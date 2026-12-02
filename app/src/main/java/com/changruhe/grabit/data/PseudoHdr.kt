package com.changruhe.grabit.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 伪 HDR：把 SDR JPEG 转成 ISO 21496-1 / UltraHDR 增益图 JPEG（安卓 14+ / iOS 18+ 相册原生 HDR 显示）。
 * 结构按 google/libultrahdr JpegR 布局逐字节对齐：
 * 主图  = SOI, APP0 JFIF, APP1 XMP(Version+Container Primary/GainMap), APP2 ISO(version-only),
 *         DQT/SOF/DHT, APP2 MPF, SOS..EOI
 * 增益图 = SOI, APP1 XMP(hdrgm 参数), APP2 ISO(二进制元数据包), 其余 JPEG
 * 仅用于明确为 HDR 的笔记（uhdr 路径 / wgth 样式），SDR 笔记不做处理。
 */
object PseudoHdr {
    const val STRENGTH = 4.0
    private const val OFFSET = 1.0 / 64.0

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun smoothstep(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    /** SDR JPEG 文件 → UltraHDR JPEG 字节 */
    fun convertFile(input: File): ByteArray {
        val bmp = BitmapFactory.decodeFile(input.absolutePath)
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val (maxRec, gmPix, gw, gh) = gainmapPixels(px, w, h)
        val primary = primaryJpeg(px, w, h)
        val gainmap = assembleGainmap(gainmapJpeg(gmPix, gw, gh), maxRec)
        return assemble(primary, gainmap, maxRec)
    }

    /**
     * 增益图计算：返回 (maxRec stops(log2), 8bit 像素, 宽)
     * rec = log2((L*gain+off)/(L+off))，增益曲线只提亮中高光，暗部不动
     */
    fun gainmapPixels(px: IntArray, w: Int, h: Int): Quad {
        val gw = w / 2
        val gh = h / 2
        val gmPix = ByteArray(gw * gh)
        var maxRec = 0.05
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                val x = min(gx * 2, w - 1)
                val y = min(gy * 2, h - 1)
                val p = px[y * w + x]
                val lr = srgbToLinear((p shr 16 and 0xFF).toDouble())
                val lg = srgbToLinear((p shr 8 and 0xFF).toDouble())
                val lb = srgbToLinear((p and 0xFF).toDouble())
                val l = 0.2126 * lr + 0.7152 * lg + 0.0722 * lb
                val g = 1.0 + STRENGTH * smoothstep(0.20, 1.0, l).pow(1.3)
                val rec = Math.log((l * g + OFFSET) / (l + OFFSET)) / Math.log(2.0)
                if (rec > maxRec) maxRec = rec
                gmPix[gy * gw + gx] = ((rec / maxRec * 255.0) + 0.5).toInt().coerceIn(0, 255).toByte()
            }
        }
        return Quad(maxRec, gmPix, gw, gh)
    }

    data class Quad(val maxRec: Double, val pix: ByteArray, val gw: Int, val gh: Int)

    private fun primaryJpeg(px: IntArray, w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun gainmapJpeg(gm: ByteArray, gw: Int, gh: Int): ByteArray {
        val bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val v = gm[y * gw + x].toInt() and 0xFF
                bmp.setPixel(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v)
            }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /** 组装（与 python v2 样片逐字节一致）：head = SOI+APP0+XMP+ISO+mid；MPF 紧贴 SOS；增益图追加 */
    fun assemble(primary: ByteArray, gainmap: ByteArray, maxRec: Double): ByteArray {
        val maxRecTxt = "%.6f".format(maxRec)
        var insertAt = 2
        if (primary.size > 6 && primary[2] == 0xFF.toByte() && primary[3] == 0xE0.toByte()) {
            val app0Len = ((primary[4].toInt() and 0xFF) shl 8) or (primary[5].toInt() and 0xFF)
            insertAt = 4 + app0Len
        }
        var sos = -1
        var scan = insertAt
        while (scan + 4 <= primary.size) {
            if (primary[scan] != 0xFF.toByte()) { scan++; continue }
            val marker = primary[scan + 1].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) { sos = scan; break }
            if (marker == 0x01 || marker in 0xD0..0xD7) { scan += 2; continue }
            val len = ((primary[scan + 2].toInt() and 0xFF) shl 8) or (primary[scan + 3].toInt() and 0xFF)
            scan += 2 + len
        }
        require(sos > 0) { "主图缺少 SOS" }

        val app0 = primary.copyOfRange(2, insertAt)
        val mid = primary.copyOfRange(insertAt, sos)      // DQT/SOF/DHT（APP0 已剔除）
        val tail = primary.copyOfRange(sos, primary.size) // SOS..EOI

        // 主图 XMP：仅 Version + Container（参数在增益图自己的 XMP 里）
        val xmp = ("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.2\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description xmlns:Container=\"http://ns.google.com/photos/1.0/container/\" " +
            "xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\" " +
            "xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0\" hdrgm:Version=\"1.0\">" +
            "<Container:Directory><rdf:Seq>" +
            "<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\"/></rdf:li>" +
            "<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Semantic=\"GainMap\" Item:Mime=\"image/jpeg\" Item:Length=\"${gainmap.size}\"/></rdf:li>" +
            "</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>")
        val xmpSeg = app1Segment(xmp.toByteArray(Charsets.ISO_8859_1))
        val isoSeg = app2Segment(("urn:iso:std:iso:ts:21496:-1\u0000" + "\u0000\u0000\u0000\u0000\u0000").toByteArray(Charsets.ISO_8859_1))

        val head = ByteArray(0) + primary.copyOfRange(0, 2) + app0 + xmpSeg + isoSeg + mid
        val mpfPos = head.size + 8
        val mpfLen = 90
        val primarySize = head.size + mpfLen + tail.size
        val mpf = mpfSegment(primarySize, gainmap.size, primarySize - mpfPos)
        val out = ByteArray(primarySize + gainmap.size)
        var pos = 0
        System.arraycopy(head, 0, out, pos, head.size); pos += head.size
        System.arraycopy(mpf, 0, out, pos, mpf.size); pos += mpf.size
        System.arraycopy(tail, 0, out, pos, tail.size); pos += tail.size
        System.arraycopy(gainmap, 0, out, pos, gainmap.size)
        return out
    }

    private fun app1Segment(payload: ByteArray): ByteArray {
        val ns = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
        val len = 2 + ns.size + payload.size
        val out = ByteArray(2 + len)
        out[0] = 0xFF.toByte(); out[1] = 0xE1.toByte()
        out[2] = ((len shr 8) and 0xFF).toByte(); out[3] = (len and 0xFF).toByte()
        System.arraycopy(ns, 0, out, 4, ns.size)
        System.arraycopy(payload, 0, out, 4 + ns.size, payload.size)
        return out
    }

    private fun app2Segment(payload: ByteArray): ByteArray {
        val len = 2 + payload.size
        val out = ByteArray(2 + len)
        out[0] = 0xFF.toByte(); out[1] = 0xE2.toByte()
        out[2] = ((len shr 8) and 0xFF).toByte(); out[3] = (len and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    /** 增益图元数据装配：SOI + XMP(参数) + ISO(二进制包) + 去掉 SOI 的灰度 JPEG */
    fun assembleGainmap(gmJpeg: ByteArray, maxRec: Double): ByteArray {
        val maxRecTxt = "%.6f".format(maxRec)
        val xmp = ("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.2\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0\" " +
            "hdrgm:Version=\"1.0\" hdrgm:GainMapMin=\"0\" hdrgm:GainMapMax=\"$maxRecTxt\" hdrgm:Gamma=\"1\" " +
            "hdrgm:OffsetSDR=\"0.015625\" hdrgm:OffsetHDR=\"0.015625\" " +
            "hdrgm:HDRCapacityMin=\"0\" hdrgm:HDRCapacityMax=\"$maxRecTxt\" " +
            "hdrgm:BaseRenditionIsHDR=\"False\"/>" +
            "</rdf:RDF></x:xmpmeta>")
        val xmpSeg = app1Segment(xmp.toByteArray(Charsets.ISO_8859_1))
        val isoSeg = app2Segment(("urn:iso:std:iso:ts:21496:-1\u0000").toByteArray(Charsets.ISO_8859_1) + isoPacket(maxRec))
        val out = ByteArray(2 + xmpSeg.size + isoSeg.size + gmJpeg.size - 2)
        out[0] = 0xFF.toByte(); out[1] = 0xD8.toByte()
        System.arraycopy(xmpSeg, 0, out, 2, xmpSeg.size)
        System.arraycopy(isoSeg, 0, out, 2 + xmpSeg.size, isoSeg.size)
        System.arraycopy(gmJpeg, 2, out, 2 + xmpSeg.size + isoSeg.size, gmJpeg.size - 2)
        return out
    }

    /** ISO 21496-1 二进制元数据包（uhdr_gainmap_metadata_frac::encodeGainmapMetadata，单通道） */
    private fun isoPacket(maxRec: Double): ByteArray {
        fun frac(v: Double): Pair<Int, Int> {
            val d = 1_000_000
            val n = Math.round(v * d).toInt()
            return n to d
        }
        val out = ByteArrayOutputStream()
        out.write(0); out.write(0)  // min_version
        out.write(0); out.write(0)  // writer_version
        out.write(0)                // flags：单通道
        fun u32(v: Int) { out.write((v ushr 24) and 0xFF); out.write((v ushr 16) and 0xFF); out.write((v ushr 8) and 0xFF); out.write(v and 0xFF) }
        // baseHdrHeadroom = 0/1，alternateHdrHeadroom = maxRec
        u32(0); u32(1)
        val (nAlt, dAlt) = frac(maxRec); u32(nAlt); u32(dAlt)
        // 单通道：gainMapMin 0/1，gainMapMax，gamma 1/1，offsets 1/64
        u32(0); u32(1)
        val (nMax, dMax) = frac(maxRec); u32(nMax); u32(dMax)
        u32(1); u32(1)
        u32(1); u32(64)
        u32(1); u32(64)
        return out.toByteArray()
    }

    private fun mpfSegment(primarySize: Int, gainmapSize: Int, gainmapOffsetFromTiff: Int): ByteArray {
        val payload = "MPF\u0000".toByteArray(Charsets.ISO_8859_1) + tiff(primarySize, gainmapSize, gainmapOffsetFromTiff)
        val len = 2 + payload.size
        val out = ByteArray(2 + len)
        out[0] = 0xFF.toByte(); out[1] = 0xE2.toByte()
        out[2] = ((len shr 8) and 0xFF).toByte(); out[3] = (len and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun tiff(primarySize: Int, gainmapSize: Int, gainmapOffsetFromTiff: Int): ByteArray {
        val t = ByteArray(82)
        t[0] = 'M'.code.toByte(); t[1] = 'M'.code.toByte(); t[2] = 0; t[3] = 42
        putU32(t, 4, 8)
        putU16(t, 8, 3)
        putU16(t, 10, 0xB000); putU16(t, 12, 7); putU32(t, 14, 4)
        t[18] = '0'.code.toByte(); t[19] = '1'.code.toByte(); t[20] = '0'.code.toByte(); t[21] = '0'.code.toByte()
        putU16(t, 22, 0xB001); putU16(t, 24, 4); putU32(t, 26, 1); putU32(t, 30, 2)
        putU16(t, 34, 0xB002); putU16(t, 36, 7); putU32(t, 38, 32); putU32(t, 42, 50)
        putU32(t, 46, 0)
        putU32(t, 50, 0x03000000)
        putU32(t, 54, primarySize)
        putU32(t, 58, 0)
        putU32(t, 66, 0)
        putU32(t, 70, gainmapSize)
        putU32(t, 74, gainmapOffsetFromTiff)
        return t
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
}
