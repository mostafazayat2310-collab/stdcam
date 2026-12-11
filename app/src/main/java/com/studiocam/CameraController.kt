package com.studiocam

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface

class CameraController(ctx: Context) {
    private val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("StudioCamCamera").also { it.start() }
    private val handler = Handler(thread.looper)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null

    var facing = CameraCharacteristics.LENS_FACING_BACK
        private set
    var sensorOrientation = 90
        private set
    var videoSize = Size(1920, 1080)
        private set
    var realtimeClock = true
        private set

    private var fpsRange: Range<Int>? = null
    private var stabilization = false
    private var continuousAf = false

    @SuppressLint("MissingPermission")
    fun open(face: Int, preview: Surface, onFail: (String) -> Unit) {
        close()
        try {
            val id = mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == face
            }
            if (id == null) {
                onFail("Camera not found")
                return
            }
            val ch = mgr.getCameraCharacteristics(id)
            facing = face
            sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            realtimeClock = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes: Array<Size> = map?.getOutputSizes(MediaRecorder::class.java) ?: emptyArray()
            videoSize = sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
                ?: sizes.firstOrNull { it.width == 1280 && it.height == 720 }
                ?: Size(1280, 720)

            fpsRange = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.filter { it.upper == 30 }
                ?.maxByOrNull { it.lower }
            stabilization = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
            continuousAf = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true

            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    createSession(listOf(preview), CameraDevice.TEMPLATE_PREVIEW)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (device === camera) device = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (device === camera) device = null
                    onFail("Camera error $error")
                }
            }, handler)
        } catch (e: Exception) {
            onFail("Cannot open camera: ${e.message}")
        }
    }

    private fun createSession(surfaces: List<Surface>, template: Int, onFailed: (() -> Unit)? = null) {
        val dev = device ?: return
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        try {
            val b = dev.createCaptureRequest(template)
            surfaces.forEach { b.addTarget(it) }
            if (continuousAf) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            fpsRange?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            if (stabilization) {
                b.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
            }
            @Suppress("DEPRECATION")
            dev.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== dev) {
                        s.close()
                        return
                    }
                    session = s
                    try {
                        s.setRepeatingRequest(b.build(), null, handler)
                    } catch (_: Exception) {
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    onFailed?.invoke()
                }
            }, handler)
        } catch (_: Exception) {
        }
    }

    fun startRecording(preview: Surface, encoderSurface: Surface, onFailed: (() -> Unit)? = null) {
        handler.post { createSession(listOf(preview, encoderSurface), CameraDevice.TEMPLATE_RECORD, onFailed) }
    }

    /** Stops frames flowing into the encoder (call before signalling end of stream). */
    fun stopFrames() {
        try {
            session?.stopRepeating()
            session?.abortCaptures()
        } catch (_: Exception) {
        }
    }

    fun returnToPreview(preview: Surface) {
        handler.post {
            if (preview.isValid) createSession(listOf(preview), CameraDevice.TEMPLATE_PREVIEW)
        }
    }

    fun close() {
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        try {
            device?.close()
        } catch (_: Exception) {
        }
        device = null
    }
}
