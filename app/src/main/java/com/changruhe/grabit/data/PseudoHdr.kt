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
        val gainmap = gainmapJpeg(gmPix, gw, gh)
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

    /** 组装：primary JPEG（SOI..EOI）+ 增益图 JPEG，按 libultrahdr JpegR 布局插入元数据段 */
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

        val params =
            "hdrgm:Version=\"1.0\" " +
            "hdrgm:GainMapMin=\"0\" " +
            "hdrgm:GainMapMax=\"$maxRecTxt\" " +
            "hdrgm:Gamma=\"1\" " +
            "hdrgm:OffsetSDR=\"0.015625\" " +
            "hdrgm:OffsetHDR=\"0.015625\" " +
            "hdrgm:HDRCapacityMin=\"0\" " +
            "hdrgm:HDRCapacityMax=\"$maxRecTxt\" " +
            "hdrgm:BaseRenditionIsHDR=\"False\" "
        val xmp =
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.2\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" " + params + ">" +
            "<Container:Directory><rdf:Seq>" +
            "<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\" Item:Length=\"0\" Item:Padding=\"0\"/></rdf:li>" +
            "<rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"GainMap\" Item:Length=\"${gainmap.size}\"/></rdf:li>" +
            "</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"
        val xmpSeg = app1Segment(
            "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1),
            xmp.toByteArray(Charsets.ISO_8859_1),
        )
        val isoSeg = app2Segment("urn:iso:std:iso:ts:21496:-1\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        val mpf = mpfSegment(primary.size + xmpSeg.size + isoSeg.size + 90, gainmap.size)

        val out = ByteArrayOutputStream(primary.size + xmpSeg.size + isoSeg.size + mpf.size + gainmap.size)
        out.write(primary, 0, insertAt)               // SOI + APP0
        out.write(xmpSeg, 0, xmpSeg.size)
        out.write(isoSeg, 0, isoSeg.size)
        out.write(primary, insertAt, sos - insertAt)  // DQT/SOF/DHT..
        out.write(mpf, 0, mpf.size)                   // MPF 紧贴 SOS
        out.write(primary, sos, primary.size - sos)   // SOS..EOI
        out.write(gainmap, 0, gainmap.size)
        return out.toByteArray()
    }

    private fun app1Segment(ns: ByteArray, payload: ByteArray): ByteArray {
        val length = 2 + ns.size + payload.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE1.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(ns, 0, out, 4, ns.size)
        System.arraycopy(payload, 0, out, 4 + ns.size, payload.size)
        return out
    }

    private fun app2Segment(payload: ByteArray): ByteArray {
        val length = 2 + payload.size
        val out = ByteArray(2 + length)
        out[0] = 0xFF.toByte(); out[1] = 0xE2.toByte()
        out[2] = ((length shr 8) and 0xFF).toByte(); out[3] = (length and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun mpfSegment(jpegPartLen: Int, gainmapSize: Int): ByteArray {
        val t = ByteArray(82)
        t[0] = 'M'.code.toByte(); t[1] = 'M'.code.toByte()
        t[2] = 0; t[3] = 42
        putU32(t, 4, 8)
        putU16(t, 8, 3)
        putU16(t, 10, 0xB000); putU16(t, 12, 7); putU32(t, 14, 4)
        t[18] = '0'.code.toByte(); t[19] = '1'.code.toByte()
        t[20] = '0'.code.toByte(); t[21] = '0'.code.toByte()
        putU16(t, 22, 0xB001); putU16(t, 24, 4); putU32(t, 26, 1); putU32(t, 30, 2)
        putU16(t, 34, 0xB002); putU16(t, 36, 7); putU32(t, 38, 32); putU32(t, 42, 50)
        putU32(t, 46, 0)
        putU32(t, 50, 0x00030000)   // attrs: JPEG + TypePrimary
        putU32(t, 54, jpegPartLen)
        putU32(t, 58, 0)            // primary dataOffset = 0
        putU16(t, 62, 0); putU16(t, 64, 0)
        putU32(t, 66, 0x00000000)   // attrs
        putU32(t, 70, gainmapSize)
        putU32(t, 74, jpegPartLen)  // gainmap 紧跟主图
        putU16(t, 78, 0); putU16(t, 80, 0)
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
}
