package com.studiocam

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.SystemClock
import com.studiocam.dsp.Biquad
import com.studiocam.dsp.ProVoiceChain
import com.studiocam.dsp.SpectralDenoiser
import com.studiocam.dsp.StudioChain
import com.studiocam.dsp.StudioReverb
import com.studiocam.dsp.VoiceGate
import android.media.audiofx.NoiseSuppressor
import com.studiocam.dsp.softLimit
import kotlin.math.abs
import kotlin.math.max

/** Live audio settings, changeable while recording. */
class AudioSettings {
    /** 0 = Raw, 1 = Clean, 2 = Pro Mic, 3 = Studio (broadcast chain: leveler + multiband + limiter). */
    @Volatile var micMode = 3
    /** 0 = Off, 1 = Soft, 2 = Hall, 3 = Cathedral. */
    @Volatile var reverb = 0
    /** Output peak level 0..1 for the UI meter. */
    @Volatile var level = 0f
}

class AudioPipeline(
    private val settings: AudioSettings,
    private val hub: MuxerHub,
    private val baseUs: Long
) {
    companion object {
        const val FS = 44100
        const val BLOCK = SpectralDenoiser.HOP
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private lateinit var codec: MediaCodec
    private var track = -1
    private val info = MediaCodec.BufferInfo()

    fun start() {
        running = true
        thread = Thread({ run() }, "StudioCamAudio").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(6000)
        settings.level = 0f
    }

    @SuppressLint("MissingPermission")
    private fun run() {
        val minBuf = AudioRecord.getMinBufferSize(FS, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, FS, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(minBuf * 4, 16384)
        )
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, FS, 2)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val denoiser = SpectralDenoiser()
        val windHpf = Biquad.highPass(FS, 90f, 0.707f)
        val pro = ProVoiceChain(FS)
        val studio = StudioChain(FS)
        val reverb = StudioReverb(FS)
        val gate = VoiceGate(FS)
        val platformNs: NoiseSuppressor? = try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId) else null
        } catch (_: Exception) { null }
        var lastMode = -1

        val shorts = ShortArray(BLOCK)
        val block = FloatArray(BLOCK)
        val rawCopy = FloatArray(BLOCK)
        val pcm = ByteArray(BLOCK * 4)
        var total = 0L
        var firstPts = -1L
        var peak = 0f

        try {
            rec.startRecording()
            while (running) {
                var got = 0
                while (got < BLOCK && running) {
                    val n = rec.read(shorts, got, BLOCK - got)
                    if (n <= 0) {
                        running = false
                        break
                    }
                    got += n
                }
                if (got < BLOCK) break

                if (firstPts < 0) {
                    firstPts = SystemClock.elapsedRealtimeNanos() / 1000 - BLOCK * 1_000_000L / FS - baseUs
                    if (firstPts < 0) firstPts = 0
                }

                for (i in 0 until BLOCK) block[i] = shorts[i] / 32768f
                System.arraycopy(block, 0, rawCopy, 0, BLOCK)

                val mode = settings.micMode
                val rv = settings.reverb
                if (mode != lastMode) {
                    try { platformNs?.setEnabled(mode >= 1) } catch (_: Exception) {}
                    lastMode = mode
                }

                // Denoiser always runs so its noise profile stays learned when switching modes.
                denoiser.process(block)
                if (mode == 0) {
                    System.arraycopy(rawCopy, 0, block, 0, BLOCK)
                } else if (mode == 1) {
                    for (i in 0 until BLOCK) block[i] = gate.process(windHpf.process(block[i]))
                } else if (mode == 2) {
                    for (i in 0 until BLOCK) block[i] = pro.process(gate.process(block[i]))
                } else {
                    for (i in 0 until BLOCK) block[i] = studio.process(gate.process(block[i]))
                }

                if (rv > 0) reverb.setPreset(rv)

                var p = 0
                for (i in 0 until BLOCK) {
                    val l: Float
                    val r: Float
                    if (rv > 0) {
                        reverb.process(block[i])
                        l = softLimit(reverb.outL)
                        r = softLimit(reverb.outR)
                    } else {
                        val m = softLimit(block[i])
                        l = m
                        r = m
                    }
                    peak = max(peak, max(abs(l), abs(r)))
                    val sl = (l * 32767f).toInt().coerceIn(-32768, 32767)
                    val sr = (r * 32767f).toInt().coerceIn(-32768, 32767)
                    pcm[p++] = (sl and 0xFF).toByte()
                    pcm[p++] = ((sl shr 8) and 0xFF).toByte()
                    pcm[p++] = (sr and 0xFF).toByte()
                    pcm[p++] = ((sr shr 8) and 0xFF).toByte()
                }
                settings.level = peak
                peak *= 0.85f

                val pts = firstPts + total * 1_000_000L / FS
                feed(pcm, BLOCK * 4, pts, false)
                total += BLOCK
                drain(false)
            }
        } catch (_: Exception) {
        }

        try {
            feed(ByteArray(0), 0, firstPts.coerceAtLeast(0) + total * 1_000_000L / FS, true)
            drain(true)
        } catch (_: Exception) {
        }
        try { platformNs?.release() } catch (_: Exception) {}
        try { rec.stop() } catch (_: Exception) {}
        try { rec.release() } catch (_: Exception) {}
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }

    private fun feed(data: ByteArray, size: Int, ptsUs: Long, eos: Boolean) {
        for (attempt in 0 until 20) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf = codec.getInputBuffer(idx)!!
                buf.clear()
                if (size > 0) buf.put(data, 0, size)
                codec.queueInputBuffer(
                    idx, 0, size, ptsUs,
                    if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                )
                return
            }
            drain(false)
            if (!eos && attempt >= 1) return
        }
    }

    private fun drain(eos: Boolean): Boolean {
        var tries = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos || ++tries > 300) return false
            } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = hub.addTrack(codec.outputFormat)
            } else if (i >= 0) {
                val buf = codec.getOutputBuffer(i)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (buf != null && info.size > 0 && track >= 0) hub.write(track, buf, info)
                codec.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            }
        }
    }
}
