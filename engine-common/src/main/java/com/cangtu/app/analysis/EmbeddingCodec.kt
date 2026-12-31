package com.cangtu.app.analysis

/**
 * 相似图片特征向量的存储编解码：512 维 float32 向量压成 fp16 存 BLOB（1024 字节/张）。
 * 向量已 L2 归一化，fp16 量化对余弦相似度的影响在 1e-3 量级，对「找相似」足够。
 */
object EmbeddingCodec {
    const val DIM = 512
    const val BYTES = DIM * 2

    fun encode(vector: FloatArray): ByteArray {
        require(vector.size == DIM) { "特征维度应为 $DIM" }
        val out = ByteArray(BYTES)
        for (i in 0 until DIM) {
            val h = floatToHalf(vector[i])
            out[i * 2] = (h and 0xFF).toByte()
            out[i * 2 + 1] = ((h ushr 8) and 0xFF).toByte()
        }
        return out
    }

    /** 解码回 float32 向量；长度不对（含失败占位的空数组）或含非有限值时返回 null */
    fun decode(bytes: ByteArray?): FloatArray? {
        if (bytes == null || bytes.size != BYTES) return null
        val out = FloatArray(DIM)
        for (i in 0 until DIM) {
            val h = (bytes[i * 2].toInt() and 0xFF) or ((bytes[i * 2 + 1].toInt() and 0xFF) shl 8)
            val v = halfToFloat(h)
            if (!v.isFinite()) return null
            out[i] = v
        }
        return out
    }

    /** float32 -> IEEE 754 fp16（四舍五入到最近偶数） */
    private fun floatToHalf(value: Float): Int {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exp = (bits ushr 23) and 0xFF
        val mant = bits and 0x007FFFFF
        if (exp == 0xFF) return sign or 0x7C00 or (mant ushr 13)
        val e = exp - 112
        if (e >= 0x1F) return sign or 0x7C00
        if (e <= 0) {
            if (e < -10) return sign
            val full = mant or 0x00800000
            val shift = 14 - e
            val half = full ushr shift
            val roundBit = (full ushr (shift - 1)) and 1
            return sign or (half + roundBit)
        }
        val half = sign or (e shl 10) or (mant ushr 13)
        val remainder = mant and 0x1FFF
        return if (remainder > 0x1000 || (remainder == 0x1000 && (half and 1) == 1)) half + 1 else half
    }

    /** IEEE 754 fp16 -> float32 */
    private fun halfToFloat(h: Int): Float {
        val sign = (h ushr 15) and 1
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF
        val bits = when {
            exp == 0 -> if (mant == 0) {
                sign shl 31
            } else {
                var m = mant
                var e = 127 - 14
                while (m and 0x400 == 0) {
                    m = m shl 1
                    e--
                }
                (sign shl 31) or (e shl 23) or ((m and 0x3FF) shl 13)
            }
            exp == 0x1F -> (sign shl 31) or 0x7F800000 or (mant shl 13)
            else -> (sign shl 31) or ((exp + 112) shl 23) or (mant shl 13)
        }
        return Float.fromBits(bits)
    }
}
