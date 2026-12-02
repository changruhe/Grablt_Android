package com.changruhe.grabit.data

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 基线灰度 JPEG 编码器（单分量，ITU-T T.81 Annex K 标准 Huffman 表）。
 * 安卓 Bitmap.compress 只能出 3 分量 YCbCr JPEG，而 UltraHDR 增益图必须是单分量灰度，
 * 否则部分相册解码器（OPPO 实测）不渲染 HDR。纯 Kotlin，JVM 可测。
 */
object GrayJpegEncoder {
    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
    )
    private val Q_LUMA = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
    )
    // Annex K 亮度 DC 码表：code[length][code] = (size<<16)|code... 用 (长度, 码值) 查表
    private val DC_BITS = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
    private val DC_VALS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
    private val AC_BITS = intArrayOf(
        0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d,
    )
    private val AC_VALS = intArrayOf(
        0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
        0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
        0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
        0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
        0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
        0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
        0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
        0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
        0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
        0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
        0xf9, 0xfa,
    )

    private class BitWriter {
        val out = java.io.ByteArrayOutputStream()
        private var buf = 0
        private var cnt = 0
        fun write(bits: Int, n: Int) {
            for (i in n - 1 downTo 0) {
                buf = (buf shl 1) or ((bits shr i) and 1)
                cnt++
                if (cnt == 8) { out.write(buf); if (buf == 0xFF) out.write(0); buf = 0; cnt = 0 }
            }
        }
        fun flush() { while (cnt != 0) write(1, 1) }
    }

    /** 由 BITS/VALS 建码表：map[(size shl 8) or code] = (length shl 16) or codeValue */
    private fun buildHuffman(bits: IntArray, vals: IntArray): HashMap<Int, Int> {
        val map = HashMap<Int, Int>()
        var code = 0
        var k = 0
        for (len in 1..16) {
            for (i in 0 until bits[len - 1]) {
                val v = vals[k++]
                map[v] = (len shl 16) or code
                code++
            }
            code = code shl 1
        }
        return map
    }
    private val DC_TABLE = buildHuffman(DC_BITS, DC_VALS)
    private val AC_TABLE = buildHuffman(AC_BITS, AC_VALS)

    private class HuffmanTable(val cls: Int, val bits: IntArray, val vals: IntArray) {
        fun write(): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(0xFF); out.write(0xC4)   // DHT
            val len = 2 + 1 + 16 + vals.size
            out.write((len shr 8) and 0xFF); out.write(len and 0xFF)
            out.write(cls)
            for (b in bits) out.write(b)
            for (v in vals) out.write(v)
            return out.toByteArray()
        }
    }

    /** gray: w*h 单通道 0..255 */
    fun encode(gray: ByteArray, w: Int, h: Int, quality: Int = 88): ByteArray {
        val q = quality.coerceIn(1, 100)
        val scale = if (q < 50) 5000 / q else 200 - q * 2
        // 自然序量化表（用于量化），DQT 段按 zigzag 序写入
        val qt = IntArray(64) { ((Q_LUMA[it] * scale + 50) / 100).coerceIn(1, 255) }

        val out = java.io.ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8)                                     // SOI
        // DQT
        out.write(0xFF); out.write(0xDB); out.write(0); out.write(67); out.write(0)
        for (it in 0 until 64) out.write(qt[ZIGZAG[it]])
        // SOF0
        out.write(0xFF); out.write(0xC0); out.write(0); out.write(11); out.write(8)
        out.write((h shr 8) and 0xFF); out.write(h and 0xFF)
        out.write((w shr 8) and 0xFF); out.write(w and 0xFF)
        out.write(1); out.write(1); out.write(0x11); out.write(0)          // 1 component, sampling 1x1, qt 0
        out.write(HuffmanTable(0x00, DC_BITS, DC_VALS).write())
        out.write(HuffmanTable(0x10, AC_BITS, AC_VALS).write())
        // SOS
        out.write(0xFF); out.write(0xDA); out.write(0); out.write(8); out.write(1); out.write(1); out.write(0); out.write(0); out.write(63); out.write(0)

        val bw = BitWriter()
        var prevDc = 0
        val block = DoubleArray(64)
        val coef = IntArray(64)
        val cosTable = DoubleArray(64) { i -> cos((2 * (i % 8) + 1) * (i / 8) * Math.PI / 16.0) }
        for (by in 0 until h step 8) {
            for (bx in 0 until w step 8) {
                // 取块（边缘重复最后一行/列）
                for (y in 0 until 8) {
                    val sy = if (by + y < h) by + y else h - 1
                    for (x in 0 until 8) {
                        val sx = if (bx + x < w) bx + x else w - 1
                        block[y * 8 + x] = (gray[sy * w + sx].toInt() and 0xFF) - 128.0
                    }
                }
                // 分离 DCT
                for (u in 0 until 8) for (v in 0 until 8) {
                    var s = 0.0
                    for (x in 0 until 8) {
                        val cx = cosTable[v * 8 + x]
                        var t = 0.0
                        for (y in 0 until 8) t += block[y * 8 + x] * cosTable[u * 8 + y]
                        s += t * cx
                    }
                    val cu = if (u == 0) 0.3535533905932738 else 0.5   // sqrt(1/8), sqrt(2/8)
                    val cv = if (v == 0) 0.3535533905932738 else 0.5
                    coef[u * 8 + v] = ((s * cu * cv) / qt[u * 8 + v]).roundToInt()
                }
                // DC 差分
                val dc = coef[0]
                val diff = dc - prevDc
                prevDc = dc
                writeHuffman(bw, DC_TABLE, sizeOf(diff))
                writeBits(bw, diff)
                // AC 游程
                var run = 0
                for (k in 1 until 64) {
                    val v = coef[ZIGZAG[k]]
                    if (v == 0) { run++; continue }
                    while (run > 15) { writeHuffman(bw, AC_TABLE, 0xF0); run -= 16 }
                    val sz = sizeOf(v)
                    writeHuffman(bw, AC_TABLE, (run shl 4) or sz)
                    writeBits(bw, v)
                    run = 0
                }
                if (run > 0) writeHuffman(bw, AC_TABLE, 0x00)   // EOB
            }
        }
        bw.flush()
        out.write(bw.out.toByteArray())
        out.write(0xFF); out.write(0xD9)                                     // EOI
        return out.toByteArray()
    }

    private fun sizeOf(v: Int): Int {
        var s = 0
        var a = if (v < 0) -v else v
        while (a > 0) { s++; a = a shr 1 }
        return s
    }

    private fun writeBits(bw: BitWriter, v: Int) {
        val s = sizeOf(v)
        if (s == 0) return
        // 负数取反的低 s 位
        val bits = if (v < 0) (v - 1) and ((1 shl s) - 1) else v
        bw.write(bits, s)
    }

    private fun writeHuffman(bw: BitWriter, table: HashMap<Int, Int>, symbol: Int) {
        val e = table[symbol] ?: error("huffman 符号缺失 $symbol")
        bw.write(e and 0xFFFF, e shr 16)
    }
}
