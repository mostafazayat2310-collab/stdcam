package com.studiocam

import android.content.ContentValues
import android.content.Context
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.hardware.camera2.CameraCharacteristics
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ties camera + video encoder + audio pipeline + muxer together and saves to Movies/StudioCam. */
class Recorder(
    private val ctx: Context,
    private val camera: CameraController,
    private val settings: AudioSettings
) {
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var hub: MuxerHub? = null
    private var video: VideoEncoder? = null
    private var audio: AudioPipeline? = null
    private var gl: GlMirror? = null

    fun start(preview: Surface, orientationHint: Int, mirror: Boolean) {
        val baseUs = SystemClock.elapsedRealtimeNanos() / 1000
        val name = "StudioCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/StudioCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val u = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Cannot create file")
        uri = u
        val p = resolver.openFileDescriptor(u, "rw") ?: throw IllegalStateException("Cannot open file")
        pfd = p

        val muxer = MediaMuxer(p.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(orientationHint)
        val h = MuxerHub(muxer)
        hub = h

        val v = VideoEncoder(h, camera.videoSize.width, camera.videoSize.height, baseUs, camera.realtimeClock)
        v.start()
        video = v

        val a = AudioPipeline(settings, h, baseUs)
        a.start()
        audio = a

        var camSurface = v.inputSurface
        if (mirror && camera.facing == CameraCharacteristics.LENS_FACING_FRONT) {
            try {
                val g = GlMirror(v.inputSurface, camera.videoSize.width, camera.videoSize.height)
                g.start()
                gl = g
                camSurface = g.inputSurface
            } catch (_: Exception) {
                gl = null   // fall back to direct (unmirrored) recording
            }
        }
        camera.startRecording(preview, camSurface) {
            // GL path could not be configured: fall back to direct (unmirrored) recording.
            if (gl != null) {
                gl?.stop()
                gl = null
                camera.startRecording(preview, v.inputSurface)
            }
        }
    }

    fun stop(preview: Surface, onDone: (Boolean) -> Unit) {
        Thread({
            var ok = false
            try {
                camera.stopFrames()
                gl?.stop()
                gl = null
                video?.stop()
                audio?.stop()
                ok = hub?.stop() ?: false
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
            val u = uri
            if (u != null) {
                try {
                    if (ok) {
                        val cv = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                        ctx.contentResolver.update(u, cv, null, null)
                    } else {
                        ctx.contentResolver.delete(u, null, null)
                    }
                } catch (_: Exception) {
                }
            }
            video = null
            audio = null
            hub = null
            pfd = null
            uri = null
            camera.returnToPreview(preview)
            onDone(ok)
        }, "StudioCamStop").start()
    }
}
