package com.callagent.gateway.phonegateway

/** G.711 mu-law for PCM16 little-endian mono. */
object UlawCodec {
    private const val BIAS = 0x84
    private const val CLIP = 32635

    fun encodeSample(pcm: Int): Byte {
        var s = pcm
        val sign = if (s < 0) 0x80 else 0
        if (s < 0) s = -s
        if (s > CLIP) s = CLIP
        s += BIAS
        var exponent = 7
        var mask = 0x4000
        while (exponent > 0 && (s and mask) == 0) {
            exponent--
            mask = mask shr 1
        }
        val mantissa = (s shr (exponent + 3)) and 0x0F
        return (sign or (exponent shl 4) or mantissa).inv().toByte()
    }

    fun decodeSample(ulaw: Byte): Int {
        val u = ulaw.toInt().inv() and 0xFF
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        val magnitude = (((mantissa shl 3) + BIAS) shl exponent) - BIAS
        return if ((u and 0x80) != 0) -magnitude else magnitude
    }

    /** PCM16 LE bytes to mu-law, one byte per sample. */
    fun encode(pcm: ByteArray): ByteArray {
        val n = pcm.size / 2
        val out = ByteArray(n)
        for (i in 0 until n) {
            val s = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort().toInt()
            out[i] = encodeSample(s)
        }
        return out
    }

    /** mu-law bytes to PCM16 LE bytes. */
    fun decode(ulaw: ByteArray): ByteArray {
        val out = ByteArray(ulaw.size * 2)
        for (i in ulaw.indices) {
            val s = decodeSample(ulaw[i])
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }
}
