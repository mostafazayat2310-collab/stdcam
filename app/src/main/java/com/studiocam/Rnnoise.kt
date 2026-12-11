package com.studiocam

/** JNI bridge to RNNoise (neural noise suppressor). Optional: if the native lib is missing, available = false. */
object Rnnoise {
    @Volatile
    var available = false
        private set

    init {
        try {
            System.loadLibrary("rnnoise_jni")
            available = true
        } catch (_: Throwable) {
            available = false
        }
    }

    @JvmStatic external fun create(): Long
    @JvmStatic external fun process(state: Long, input: FloatArray, output: FloatArray): Float
    @JvmStatic external fun destroy(state: Long)
}

/**
 * Feeds RNNoise (480-sample frames @ 48 kHz) from 256-sample blocks.
 * Processes in place, adds about 10 ms of latency.
 */
class RnnoiseDenoiser {
    private val state: Long = Rnnoise.create()
    private val inBuf = FloatArray(480 * 2)
    private var inCount = 0
    private val outBuf = FloatArray(480 * 3)
    private var outCount = 480            // primed with silence so output never runs dry
    private val frameIn = FloatArray(480)
    private val frameOut = FloatArray(480)

    init {
        if (state == 0L) throw IllegalStateException("RNNoise create failed")
    }

    fun process(block: FloatArray) {
        for (i in block.indices) inBuf[inCount++] = block[i] * 32768f
        while (inCount >= 480) {
            System.arraycopy(inBuf, 0, frameIn, 0, 480)
            Rnnoise.process(state, frameIn, frameOut)
            System.arraycopy(frameOut, 0, outBuf, outCount, 480)
            outCount += 480
            val rem = inCount - 480
            System.arraycopy(inBuf, 480, inBuf, 0, rem)
            inCount = rem
        }
        for (i in block.indices) block[i] = outBuf[i] / 32768f
        val rem = outCount - block.size
        System.arraycopy(outBuf, block.size, outBuf, 0, rem)
        outCount = rem
    }

    fun release() {
        Rnnoise.destroy(state)
    }
}
