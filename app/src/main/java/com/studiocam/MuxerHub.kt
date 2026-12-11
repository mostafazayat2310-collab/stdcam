package com.studiocam

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.nio.ByteBuffer

/** Thread-safe wrapper: waits for both tracks, queues early samples, then writes. */
class MuxerHub(private val muxer: MediaMuxer, private val expectedTracks: Int = 2) {
    private class Pending(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private var added = 0
    private var started = false
    private var wroteAny = false
    private val pending = ArrayList<Pending>()

    @Synchronized
    fun addTrack(format: MediaFormat): Int {
        val idx = muxer.addTrack(format)
        added++
        if (added == expectedTracks) {
            muxer.start()
            started = true
            for (p in pending) {
                muxer.writeSampleData(p.track, p.data, p.info)
                wroteAny = true
            }
            pending.clear()
        }
        return idx
    }

    @Synchronized
    fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        data.position(info.offset)
        data.limit(info.offset + info.size)
        if (!started) {
            val copy = ByteBuffer.allocate(info.size)
            copy.put(data)
            copy.flip()
            val i = MediaCodec.BufferInfo()
            i.set(0, info.size, info.presentationTimeUs, info.flags)
            pending.add(Pending(track, copy, i))
        } else {
            muxer.writeSampleData(track, data, info)
            wroteAny = true
        }
    }

    /** Returns true if a valid file was produced. */
    @Synchronized
    fun stop(): Boolean {
        var ok = false
        try {
            if (started) {
                muxer.stop()
                ok = wroteAny
            }
        } catch (_: Exception) {
        }
        try {
            muxer.release()
        } catch (_: Exception) {
        }
        pending.clear()
        return ok
    }
}
