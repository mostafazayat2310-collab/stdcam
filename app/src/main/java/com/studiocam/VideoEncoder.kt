package com.studiocam

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface

class VideoEncoder(
    private val hub: MuxerHub,
    private val width: Int,
    private val height: Int,
    private val baseUs: Long,
    private val cameraClockIsRealtime: Boolean
) {
    private lateinit var codec: MediaCodec
    lateinit var inputSurface: Surface
        private set
    private var thread: Thread? = null

    fun start() {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 14_000_000)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
        thread = Thread({ drainLoop() }, "StudioCamVideoDrain").also { it.start() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        var track = -1
        var clockMode = 0            // 0 = undecided, 1 = camera clock, 2 = arrival-time clock
        var arrivalShiftUs = 0L
        var lastPts = -1L
        try {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, 10_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = hub.addTrack(codec.outputFormat)
                } else if (i >= 0) {
                    val buf = codec.getOutputBuffer(i)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buf != null && info.size > 0 && track >= 0) {
                        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000 - baseUs
                        if (clockMode == 0) {
                            val cand = info.presentationTimeUs - baseUs
                            if (cameraClockIsRealtime && cand >= -100_000 && cand <= nowUs + 100_000) {
                                clockMode = 1
                            } else {
                                clockMode = 2
                                arrivalShiftUs = nowUs - 60_000 - info.presentationTimeUs
                            }
                        }
                        var pts = if (clockMode == 1) info.presentationTimeUs - baseUs
                        else info.presentationTimeUs + arrivalShiftUs
                        if (pts < 0) pts = 0
                        if (pts <= lastPts) pts = lastPts + 1000   // always increasing
                        lastPts = pts
                        info.presentationTimeUs = pts
                        hub.write(track, buf, info)
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } catch (_: Exception) {
        }
    }

    fun stop() {
        try {
            codec.signalEndOfInputStream()
        } catch (_: Exception) {
        }
        thread?.join(4000)
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (_: Exception) {
        }
        try {
            inputSurface.release()
        } catch (_: Exception) {
        }
    }
}
