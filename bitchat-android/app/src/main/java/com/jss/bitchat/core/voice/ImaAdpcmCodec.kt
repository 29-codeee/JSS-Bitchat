package com.jss.bitchat.core.voice

import kotlin.math.abs

/**
 * Standard 4-bit IMA ADPCM codec for 8 kHz mono 16-bit PCM voice audio.
 *
 * Achieves 4:1 compression (16-bit PCM -> 4-bit nibbles, ~32 kbps at 8 kHz)
 * with self-contained per-frame state headers so dropped BLE packets never
 * corrupt subsequent audio frames.
 *
 * Frame layout:
 * - Bytes 0..1: initial predictor sample (signed 16-bit little-endian)
 * - Byte  2:    initial step table index (0..88)
 * - Byte  3:    reserved (0)
 * - Bytes 4..N: packed 4-bit ADPCM nibbles (low nibble first, high nibble second)
 */
object ImaAdpcmCodec {

    const val HEADER_BYTES: Int = 4

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    /**
     * Encodes [pcm] samples (16-bit signed) into a self-contained IMA ADPCM block.
     */
    fun encode(pcm: ShortArray, sampleCount: Int = pcm.size): ByteArray {
        require(sampleCount > 0 && sampleCount <= pcm.size) {
            "Invalid sampleCount $sampleCount for pcm size ${pcm.size}"
        }
        val nibbleCount = sampleCount - 1
        val payloadBytes = (nibbleCount + 1) / 2
        val out = ByteArray(HEADER_BYTES + payloadBytes)

        var predictor = pcm[0].toInt()
        var index = 0

        // Write 4-byte block header
        out[0] = (predictor and 0xFF).toByte()
        out[1] = ((predictor shr 8) and 0xFF).toByte()
        out[2] = index.toByte()
        out[3] = 0

        var outPos = HEADER_BYTES
        var lowNibble = true
        var currentByte = 0

        for (i in 1 until sampleCount) {
            val sample = pcm[i].toInt()
            var diff = sample - predictor
            var code = 0
            if (diff < 0) {
                code = 8
                diff = -diff
            }

            val step = STEP_TABLE[index]
            var delta = step shr 3
            if (diff >= step) {
                code = code or 4
                diff -= step
                delta += step
            }
            val halfStep = step shr 1
            if (diff >= halfStep) {
                code = code or 2
                diff -= halfStep
                delta += halfStep
            }
            val quarterStep = step shr 2
            if (diff >= quarterStep) {
                code = code or 1
                delta += quarterStep
            }

            predictor = if ((code and 8) != 0) predictor - delta else predictor + delta
            predictor = predictor.coerceIn(-32768, 32767)

            index = (index + INDEX_TABLE[code]).coerceIn(0, STEP_TABLE.lastIndex)

            if (lowNibble) {
                currentByte = code and 0x0F
                lowNibble = false
            } else {
                currentByte = currentByte or ((code and 0x0F) shl 4)
                out[outPos++] = currentByte.toByte()
                lowNibble = true
            }
        }

        if (!lowNibble) {
            out[outPos] = currentByte.toByte()
        }

        return out
    }

    /**
     * Decodes a self-contained IMA ADPCM block back into 16-bit signed PCM samples.
     */
    fun decode(encoded: ByteArray, expectedSamples: Int = -1): ShortArray {
        if (encoded.size < HEADER_BYTES) return ShortArray(0)

        var predictor = (encoded[0].toInt() and 0xFF) or (encoded[1].toInt() shl 8)
        var index = (encoded[2].toInt() and 0xFF).coerceIn(0, STEP_TABLE.lastIndex)

        val maxSamples = 1 + (encoded.size - HEADER_BYTES) * 2
        val totalSamples = if (expectedSamples in 1..maxSamples) expectedSamples else maxSamples
        val pcm = ShortArray(totalSamples)
        pcm[0] = predictor.toShort()

        var outIndex = 1
        for (byteIdx in HEADER_BYTES until encoded.size) {
            val packed = encoded[byteIdx].toInt() and 0xFF
            for (shift in 0..4 step 4) {
                if (outIndex >= totalSamples) break
                val code = (packed ushr shift) and 0x0F
                val step = STEP_TABLE[index]
                var delta = step shr 3
                if ((code and 4) != 0) delta += step
                if ((code and 2) != 0) delta += step shr 1
                if ((code and 1) != 0) delta += step shr 2

                predictor = if ((code and 8) != 0) predictor - delta else predictor + delta
                predictor = predictor.coerceIn(-32768, 32767)
                index = (index + INDEX_TABLE[code]).coerceIn(0, STEP_TABLE.lastIndex)

                pcm[outIndex++] = predictor.toShort()
            }
        }
        return pcm
    }

    /**
     * Computes normalized RMS speech energy (0..32767) for Voice Activity Detection
     * and live audio level metering.
     */
    fun computeMeanAbsLevel(pcm: ShortArray, sampleCount: Int = pcm.size): Int {
        if (sampleCount <= 0) return 0
        var sum = 0L
        for (i in 0 until sampleCount) {
            sum += abs(pcm[i].toInt())
        }
        return (sum / sampleCount).toInt()
    }
}
