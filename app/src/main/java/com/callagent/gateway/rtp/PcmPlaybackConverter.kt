package com.callagent.gateway.rtp

internal object PcmPlaybackConverter {
    fun convert(
        monoPcm: ByteArray,
        inputRate: Int,
        outputRate: Int,
        outputChannels: Int,
    ): ByteArray {
        val resampled = when {
            inputRate == outputRate -> monoPcm
            inputRate == outputRate * 2 -> downsampleByTwo(monoPcm)
            else -> error("Unsupported playback sample-rate conversion: $inputRate->$outputRate")
        }
        return when (outputChannels) {
            1 -> resampled
            2 -> monoToStereo(resampled)
            else -> error("Unsupported playback channel count: $outputChannels")
        }
    }

    private fun downsampleByTwo(input: ByteArray): ByteArray {
        val output = ByteArray(input.size / 2)
        var outputOffset = 0
        var inputOffset = 0
        while (inputOffset + 3 < input.size) {
            val first = readSample(input, inputOffset)
            val second = readSample(input, inputOffset + 2)
            writeSample(output, outputOffset, (first + second) / 2)
            inputOffset += 4
            outputOffset += 2
        }
        return output
    }

    private fun monoToStereo(input: ByteArray): ByteArray {
        val output = ByteArray(input.size * 2)
        var outputOffset = 0
        var inputOffset = 0
        while (inputOffset + 1 < input.size) {
            output[outputOffset] = input[inputOffset]
            output[outputOffset + 1] = input[inputOffset + 1]
            output[outputOffset + 2] = input[inputOffset]
            output[outputOffset + 3] = input[inputOffset + 1]
            inputOffset += 2
            outputOffset += 4
        }
        return output
    }

    private fun readSample(input: ByteArray, offset: Int): Int =
        (input[offset].toInt() and 0xFF) or (input[offset + 1].toInt() shl 8)

    private fun writeSample(output: ByteArray, offset: Int, sample: Int) {
        output[offset] = (sample and 0xFF).toByte()
        output[offset + 1] = ((sample shr 8) and 0xFF).toByte()
    }
}
