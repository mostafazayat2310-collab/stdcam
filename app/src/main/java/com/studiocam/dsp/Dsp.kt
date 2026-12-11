package com.studiocam.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Radix-2 complex FFT (in place). */
class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2)
    private val sinT = FloatArray(n / 2)
    private val rev = IntArray(n)

    init {
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
        for (i in 0 until n / 2) {
            val a = -2.0 * PI * i / n
            cosT[i] = cos(a).toFloat()
            sinT[i] = sin(a).toFloat()
        }
    }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]
                    val wi = if (inverse) -sinT[k] else sinT[k]
                    val xr = re[j + half]
                    val xi = im[j + half]
                    val tr = xr * wr - xi * wi
                    val ti = xr * wi + xi * wr
                    re[j + half] = re[j] - tr
                    im[j + half] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                i += size
            }
            size = size shl 1
        }
        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                re[i] = re[i] * invN
                im[i] = im[i] * invN
            }
        }
    }
}

/** RBJ cookbook biquad filter. */
class Biquad private constructor(
    private val b0: Float, private val b1: Float, private val b2: Float,
    private val a1: Float, private val a2: Float
) {
    private var z1 = 0f
    private var z2 = 0f

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    companion object {
        private fun make(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            Biquad((b0 / a0).toFloat(), (b1 / a0).toFloat(), (b2 / a0).toFloat(),
                (a1 / a0).toFloat(), (a2 / a0).toFloat())

        fun highPass(fs: Int, f: Float, q: Float): Biquad {
            val w = 2.0 * PI * f / fs
            val c = cos(w); val al = sin(w) / (2.0 * q)
            return make((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
        }

        fun lowPass(fs: Int, f: Float, q: Float): Biquad {
            val w = 2.0 * PI * f / fs
            val c = cos(w); val al = sin(w) / (2.0 * q)
            return make((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
        }

        fun peaking(fs: Int, f: Float, q: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * f / fs
            val c = cos(w); val al = sin(w) / (2.0 * q)
            return make(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }

        fun lowShelf(fs: Int, f: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * f / fs
            val c = cos(w)
            val beta = 2.0 * sqrt(a) * (sin(w) / 2.0 * sqrt(2.0))
            return make(
                a * ((a + 1) - (a - 1) * c + beta),
                2 * a * ((a - 1) - (a + 1) * c),
                a * ((a + 1) - (a - 1) * c - beta),
                (a + 1) + (a - 1) * c + beta,
                -2 * ((a - 1) + (a + 1) * c),
                (a + 1) + (a - 1) * c - beta
            )
        }

        fun highShelf(fs: Int, f: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w = 2.0 * PI * f / fs
            val c = cos(w)
            val beta = 2.0 * sqrt(a) * (sin(w) / 2.0 * sqrt(2.0))
            return make(
                a * ((a + 1) + (a - 1) * c + beta),
                -2 * a * ((a - 1) + (a + 1) * c),
                a * ((a + 1) + (a - 1) * c - beta),
                (a + 1) - (a - 1) * c + beta,
                2 * ((a - 1) - (a + 1) * c),
                (a + 1) - (a - 1) * c - beta
            )
        }
    }
}

/**
 * Streaming spectral-gating noise suppressor.
 * Tracks the stationary noise floor per frequency bin (wind, traffic hum, AC, fans)
 * and attenuates it. Works on blocks of exactly HOP samples, latency = HOP samples.
 */
class SpectralDenoiser {
    companion object {
        const val N = 512
        const val HOP = 256
        const val BINS = N / 2 + 1

        // ---- Tuning knobs ----
        private const val OVER_SUBTRACTION = 3.0f   // higher = more noise removed, more artifacts
        private const val FLOOR = 0.035f             // minimum gain (~ -29 dB)
        private const val NOISE_RISE = 1.003f        // how fast the noise floor estimate may grow per hop
    }

    private val fft = Fft(N)
    private val win = FloatArray(N) { sqrt(0.5 * (1.0 - cos(2.0 * PI * it / N))).toFloat() }
    private val prevIn = FloatArray(HOP)
    private val tail = FloatArray(HOP)
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val noise = FloatArray(BINS)
    private val psm = FloatArray(BINS)
    private val gain = FloatArray(BINS) { 1f }
    private var first = true

    /** Processes [block] (size HOP) in place. */
    fun process(block: FloatArray) {
        for (i in 0 until HOP) {
            re[i] = prevIn[i] * win[i]
            im[i] = 0f
            re[HOP + i] = block[i] * win[HOP + i]
            im[HOP + i] = 0f
        }
        System.arraycopy(block, 0, prevIn, 0, HOP)

        fft.transform(re, im, false)

        for (k in 0 until BINS) {
            val p = re[k] * re[k] + im[k] * im[k]
            psm[k] = if (first) p else 0.6f * psm[k] + 0.4f * p
            noise[k] = if (first) psm[k]
            else if (psm[k] < noise[k]) psm[k]
            else min(noise[k] * NOISE_RISE, psm[k])

            val g2 = 1f - OVER_SUBTRACTION * noise[k] / (psm[k] + 1e-12f)
            val g = if (g2 <= FLOOR * FLOOR) FLOOR else sqrt(g2)
            gain[k] += (if (g > gain[k]) 0.6f else 0.25f) * (g - gain[k])
        }
        first = false

        for (k in 0 until BINS) {
            val gl = gain[max(k - 1, 0)]
            val gr = gain[min(k + 1, BINS - 1)]
            val g = (gl + 2f * gain[k] + gr) * 0.25f
            re[k] *= g
            im[k] *= g
        }
        for (k in 1 until N / 2) {
            re[N - k] = re[k]
            im[N - k] = -im[k]
        }

        fft.transform(re, im, true)

        for (i in 0 until HOP) {
            block[i] = tail[i] + re[i] * win[i]
            tail[i] = re[HOP + i] * win[HOP + i]
        }
    }
}


/**
 * Voice-focused gate: learns how loud the speaker is (close to the mic) and cuts anything
 * much quieter than that (people talking nearby, rustling, room noise between words).
 */
class VoiceGate(fs: Int) {
    companion object {
        // ---- Tuning knobs ----
        private const val REL = 0.15f          // open threshold relative to voice level (0.15 ~ -16 dB). Higher = stricter.
        private const val ABS_MIN = 0.003f     // never open below this level (~ -50 dB)
        private const val MIN_SPEECH = 0.02f   // lowest assumed voice level
        private const val CLOSED = 0.05f       // gain when closed (~ -26 dB)
    }

    private val envAtk = Math.exp(-1.0 / (0.002 * fs)).toFloat()
    private val envRel = Math.exp(-1.0 / (0.060 * fs)).toFloat()
    private val speechDecay = Math.exp(Math.log(0.707) / fs).toFloat()   // -3 dB per second
    private val gAtk = Math.exp(-1.0 / (0.003 * fs)).toFloat()
    private val gRel = Math.exp(-1.0 / (0.150 * fs)).toFloat()
    private val holdSamples = (0.12 * fs).toInt()

    private var env = 0f
    private var speech = MIN_SPEECH
    private var gain = 1f
    private var hold = 0

    fun process(x: Float): Float {
        val a = abs(x)
        env = if (a > env) envAtk * env + (1f - envAtk) * a else envRel * env + (1f - envRel) * a
        speech = if (env > speech) speech + (env - speech) * 0.00005f
        else max(speech * speechDecay, MIN_SPEECH)
        val thr = max(speech * REL, ABS_MIN)
        val open = env > thr
        if (open) hold = holdSamples else if (hold > 0) hold--
        val target = if (open || hold > 0) 1f else CLOSED
        gain = if (target > gain) gAtk * gain + (1f - gAtk) * target
        else gRel * gain + (1f - gRel) * target
        return x * gain
    }
}

class Compressor(
    fs: Int,
    private val thresholdDb: Float,
    private val ratio: Float,
    attackMs: Float,
    releaseMs: Float,
    private val makeupDb: Float
) {
    private val atk = Math.exp(-1.0 / (attackMs / 1000.0 * fs)).toFloat()
    private val rel = Math.exp(-1.0 / (releaseMs / 1000.0 * fs)).toFloat()
    private var env = 0f

    fun process(x: Float): Float {
        val a = abs(x)
        env = if (a > env) atk * env + (1f - atk) * a else rel * env + (1f - rel) * a
        val db = 20f * log10(max(env, 1e-6f))
        val over = db - thresholdDb
        val reduction = if (over > 0f) over * (1f - 1f / ratio) else 0f
        return x * 10f.pow((makeupDb - reduction) / 20f)
    }
}

/** "Professional microphone" voice chain: clean low end, presence, air, compression. */
class ProVoiceChain(fs: Int) {
    private val hpf = Biquad.highPass(fs, 85f, 0.707f)
    private val warmth = Biquad.lowShelf(fs, 160f, 2.5f)
    private val mud = Biquad.peaking(fs, 280f, 1.0f, -2.5f)
    private val presence = Biquad.peaking(fs, 3200f, 1.0f, 3.0f)
    private val air = Biquad.highShelf(fs, 9000f, 3.0f)
    private val comp = Compressor(fs, -26f, 3.5f, 5f, 130f, 7f)

    fun process(x: Float): Float {
        var y = hpf.process(x)
        y = warmth.process(y)
        y = mud.process(y)
        y = presence.process(y)
        y = air.process(y)
        return comp.process(y)
    }
}

/**
 * Hall / cathedral style reverb (Schroeder-Freeverb topology) with pre-delay and a
 * band-limited send (no low rumble, no harsh highs) so the voice stays clear.
 * Outputs stereo through outL / outR.
 */
class StudioReverb(fs: Int) {
    private class Comb(size: Int) {
        private val buf = FloatArray(max(size, 1))
        private var idx = 0
        private var store = 0f
        fun process(input: Float, fb: Float, damp: Float): Float {
            val out = buf[idx]
            store = out * (1f - damp) + store * damp
            buf[idx] = input + store * fb
            if (++idx >= buf.size) idx = 0
            return out
        }
    }

    private class AllPass(size: Int) {
        private val buf = FloatArray(max(size, 1))
        private var idx = 0
        fun process(input: Float): Float {
            val b = buf[idx]
            val out = -input + b
            buf[idx] = input + b * 0.5f
            if (++idx >= buf.size) idx = 0
            return out
        }
    }

    private val scale = fs / 44100f
    private val combTune = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
    private val apTune = intArrayOf(556, 441, 341, 225)
    private val spread = 23

    private val combsL = Array(8) { Comb((combTune[it] * scale).toInt()) }
    private val combsR = Array(8) { Comb(((combTune[it] + spread) * scale).toInt()) }
    private val apL = Array(4) { AllPass((apTune[it] * scale).toInt()) }
    private val apR = Array(4) { AllPass(((apTune[it] + spread) * scale).toInt()) }

    private val pd = FloatArray((0.040 * fs).toInt())   // 40 ms pre-delay keeps words clear
    private var pdIdx = 0
    private val sendHp = Biquad.highPass(fs, 300f, 0.707f)
    private val sendLp = Biquad.lowPass(fs, 3800f, 0.707f)
    private val wetLpL = Biquad.lowPass(fs, 4500f, 0.707f)
    private val wetLpR = Biquad.lowPass(fs, 4500f, 0.707f)

    var outL = 0f
        private set
    var outR = 0f
        private set

    private var preset = -1
    private var fb = 0.84f
    private var damp = 0.5f
    private var wet = 0.25f

    /** 1 = Soft, 2 = Hall, 3 = Cathedral. Edit the numbers below to taste. */
    fun setPreset(p: Int) {
        if (p == preset) return
        preset = p
        when (p) {
            1 -> { fb = 0.82f; damp = 0.60f; wet = 0.065f }
            2 -> { fb = 0.87f; damp = 0.55f; wet = 0.12f }
            else -> { fb = 0.91f; damp = 0.50f; wet = 0.22f }
        }
    }

    fun process(x: Float) {
        val delayed = pd[pdIdx]
        pd[pdIdx] = x
        if (++pdIdx >= pd.size) pdIdx = 0

        val v = sendHp.process(sendLp.process(delayed)) * 0.015f
        var l = 0f
        var r = 0f
        for (i in 0 until 8) {
            l += combsL[i].process(v, fb, damp)
            r += combsR[i].process(v, fb, damp)
        }
        for (i in 0 until 4) {
            l = apL[i].process(l)
            r = apR[i].process(r)
        }
        val g = wet * 3f * (1f - fb) / 0.16f
        outL = x + wetLpL.process(l) * g
        outR = x + wetLpR.process(r) * g
    }
}

fun softLimit(x: Float): Float {
    val a = abs(x)
    return if (a < 0.8f) x else sign(x) * (0.8f + 0.2f * tanh((a - 0.8f) / 0.2f))
}


/** Linkwitz-Riley 4th order crossover. Call split(), then read lo / hi. */
class Crossover(fs: Int, f: Float) {
    private val lp1 = Biquad.lowPass(fs, f, 0.7071f)
    private val lp2 = Biquad.lowPass(fs, f, 0.7071f)
    private val hp1 = Biquad.highPass(fs, f, 0.7071f)
    private val hp2 = Biquad.highPass(fs, f, 0.7071f)
    var lo = 0f
        private set
    var hi = 0f
        private set

    fun split(x: Float) {
        lo = lp2.process(lp1.process(x))
        hi = hp2.process(hp1.process(x))
    }
}

/** Slow adaptive leveler (like Auphonic's "Adaptive Leveler"): evens out loud and quiet speakers/passages. */
class Leveler(fs: Int) {
    companion object {
        // ---- Tuning knobs ----
        private const val TARGET_DB = -18f   // target short-term RMS (about -16 LUFS for speech after limiting)
        private const val FREEZE_DB = -48f   // below this level the gain is frozen (don't boost noise)
        private const val MIN_GAIN_DB = -12f
        private const val MAX_GAIN_DB = 20f
    }

    private val rmsCoef = Math.exp(-1.0 / (0.4 * fs)).toFloat()
    private val up = Math.exp(-1.0 / (1.0 * fs)).toFloat()      // gain increases slowly (1 s)
    private val down = Math.exp(-1.0 / (0.25 * fs)).toFloat()   // gain decreases faster (250 ms)
    private var ms = 1e-6f
    private var gainDb = 0f
    private var targetDb = 0f
    private var count = 0
    private var lin = 1f

    fun process(x: Float): Float {
        ms = rmsCoef * ms + (1f - rmsCoef) * x * x
        if (++count >= 32) {
            count = 0
            val db = 10f * log10(ms + 1e-12f)
            if (db > FREEZE_DB) targetDb = (TARGET_DB - db).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            lin = 10f.pow(gainDb / 20f)
        }
        gainDb = if (targetDb > gainDb) up * gainDb + (1f - up) * targetDb
        else down * gainDb + (1f - down) * targetDb
        return x * lin
    }
}

/** Look-ahead peak limiter (1.5 ms), ceiling about -1 dBFS. */
class LookaheadLimiter(fs: Int, private val ceiling: Float = 0.89f) {
    private val len = max((0.0015 * fs).toInt(), 8)
    private val buf = FloatArray(len)
    private val absBuf = FloatArray(len)
    private var idx = 0
    private var gain = 1f
    private val atk = Math.exp(-1.0 / (0.0004 * fs)).toFloat()
    private val rel = Math.exp(-1.0 / (0.08 * fs)).toFloat()

    fun process(x: Float): Float {
        val delayed = buf[idx]
        buf[idx] = x
        absBuf[idx] = abs(x)
        if (++idx >= len) idx = 0
        var peak = 0f
        for (v in absBuf) if (v > peak) peak = v
        val target = if (peak > ceiling) ceiling / peak else 1f
        val c = if (target < gain) atk else rel
        gain = target + (gain - target) * c
        return delayed * gain
    }
}

/**
 * "Studio" chain, inspired by Auphonic's broadcast processing:
 * clean-up EQ -> de-esser -> adaptive leveler (loudness target) -> 3-band compressor -> peak limiter.
 */
class StudioChain(fs: Int) {
    companion object {
        private const val SIB_THR = 0.03f   // de-esser threshold (~ -30 dBFS in the 5-9.5 kHz band)
    }

    private val hpf = Biquad.highPass(fs, 80f, 0.707f)
    private val mud = Biquad.peaking(fs, 250f, 1.0f, -2f)
    private val presence = Biquad.peaking(fs, 3000f, 1.0f, 2.5f)
    private val air = Biquad.highShelf(fs, 10000f, 2f)

    private val sibHp = Biquad.highPass(fs, 5000f, 0.707f)
    private val sibLp = Biquad.lowPass(fs, 9500f, 0.707f)
    private val sibAtk = Math.exp(-1.0 / (0.001 * fs)).toFloat()
    private val sibRel = Math.exp(-1.0 / (0.040 * fs)).toFloat()
    private var sibEnv = 0f

    private val leveler = Leveler(fs)

    private val x1 = Crossover(fs, 250f)
    private val x2Low = Crossover(fs, 3000f)    // keeps the low band phase-aligned with the others
    private val x2High = Crossover(fs, 3000f)
    private val compLow = Compressor(fs, -26f, 2.5f, 15f, 200f, 0f)
    private val compMid = Compressor(fs, -24f, 3.0f, 8f, 120f, 0f)
    private val compHigh = Compressor(fs, -28f, 2.0f, 3f, 80f, 0f)

    private val limiter = LookaheadLimiter(fs)

    fun process(x: Float): Float {
        var y = hpf.process(x)
        y = mud.process(y)
        y = presence.process(y)
        y = air.process(y)

        // De-esser
        val sib = sibLp.process(sibHp.process(y))
        val a = abs(sib)
        sibEnv = if (a > sibEnv) sibAtk * sibEnv + (1f - sibAtk) * a else sibRel * sibEnv + (1f - sibRel) * a
        val g = if (sibEnv > SIB_THR) max((SIB_THR / sibEnv).pow(0.8f), 0.35f) else 1f
        y -= sib * (1f - g)

        // Loudness leveler
        y = leveler.process(y)

        // 3-band compression
        x1.split(y)
        x2Low.split(x1.lo)
        val low = x2Low.lo + x2Low.hi
        x2High.split(x1.hi)
        y = compLow.process(low) + compMid.process(x2High.lo) + compHigh.process(x2High.hi)

        return limiter.process(y)
    }
}
