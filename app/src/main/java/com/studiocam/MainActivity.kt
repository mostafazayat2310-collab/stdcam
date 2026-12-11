package com.studiocam

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), SurfaceHolder.Callback {

    private val settings = AudioSettings()
    private lateinit var camera: CameraController
    private lateinit var recorder: Recorder
    private lateinit var surfaceView: SurfaceView

    private lateinit var timerText: TextView
    private lateinit var recBtn: View
    private lateinit var flipBtn: TextView
    private lateinit var rotBtn: TextView
    private lateinit var mirBtn: TextView
    private lateinit var levelFill: View
    private lateinit var micButtons: List<TextView>
    private lateinit var reverbButtons: List<TextView>

    private var surfaceReady = false
    private var cameraOpen = false
    private var recording = false
    private var saving = false
    private var facing = CameraCharacteristics.LENS_FACING_BACK
    private var startedAtMs = 0L
    private var levelBarWidth = 0

    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (recording) {
                val sec = (SystemClock.elapsedRealtime() - startedAtMs) / 1000
                timerText.text = String.format("%02d:%02d", sec / 60, sec % 60)
                val w = (levelBarWidth * settings.level.coerceIn(0f, 1f)).toInt()
                levelFill.layoutParams.width = w
                levelFill.requestLayout()
            }
            ui.postDelayed(this, 100)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        camera = CameraController(this)
        recorder = Recorder(this, camera, settings)
        buildUi()
        if (!hasPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        }
        ui.post(ticker)
    }

    private fun buildUi() {
        val dm = resources.displayMetrics
        var w = dm.widthPixels
        var h = w * 16 / 9
        if (h > dm.heightPixels) {
            h = dm.heightPixels
            w = h * 9 / 16
        }
        levelBarWidth = dm.widthPixels - dp(32)

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        surfaceView = SurfaceView(this)
        surfaceView.holder.setFixedSize(1920, 1080)
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        timerText = TextView(this).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0x88000000.toInt())
            }
        }
        root.addView(
            timerText,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(36) }
        )

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(20))
            setBackgroundColor(0xB0000000.toInt())
        }

        // Level meter
        val bar = FrameLayout(this).apply { setBackgroundColor(0x33FFFFFF) }
        levelFill = View(this).apply { setBackgroundColor(0xFF00BFA5.toInt()) }
        bar.addView(levelFill, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
        panel.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)))

        panel.addView(label("MIC"))
        val mic = selector(listOf("Raw", "Clean", "Pro", "Studio")) { i ->
            settings.micMode = i
            styleSelector(micButtons, i)
        }
        micButtons = mic.second
        panel.addView(mic.first)
        styleSelector(micButtons, settings.micMode)

        panel.addView(label("REVERB"))
        val rv = selector(listOf("Off", "Soft", "Hall", "Cathedral")) { i ->
            settings.reverb = i
            styleSelector(reverbButtons, i)
        }
        reverbButtons = rv.second
        panel.addView(rv.first)
        styleSelector(reverbButtons, settings.reverb)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        flipBtn = TextView(this).apply {
            text = "FLIP"
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 14f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x44FFFFFF)
            }
            setOnClickListener { switchCamera() }
        }
        row.addView(flipBtn, LinearLayout.LayoutParams(dp(56), dp(56)))
        mirBtn = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 13f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x44FFFFFF)
            }
            setOnClickListener { toggleMirror() }
        }
        row.addView(mirBtn, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginStart = dp(10) })
        updateMirLabel()
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        recBtn = View(this).apply { setOnClickListener { toggleRecording() } }
        row.addView(recBtn, LinearLayout.LayoutParams(dp(72), dp(72)))
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        rotBtn = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 13f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x44FFFFFF)
            }
            setOnClickListener { cycleRotation() }
        }
        row.addView(rotBtn, LinearLayout.LayoutParams(dp(56), dp(56)))
        updateRotLabel()
        panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        styleRecButton()

        root.addView(
            panel,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM)
        )
        setContentView(root)
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xAAFFFFFF.toInt())
        textSize = 11f
        setPadding(dp(2), dp(10), 0, dp(4))
    }

    private fun selector(labels: List<String>, onSelect: (Int) -> Unit): Pair<LinearLayout, List<TextView>> {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val buttons = ArrayList<TextView>()
        labels.forEachIndexed { i, t ->
            val b = TextView(this).apply {
                text = t
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { onSelect(i) }
            }
            buttons.add(b)
            row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (i < labels.size - 1) dp(6) else 0
            })
        }
        return Pair(row, buttons)
    }

    private fun styleSelector(buttons: List<TextView>, selected: Int) {
        buttons.forEachIndexed { i, b ->
            b.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (i == selected) 0xFF00BFA5.toInt() else 0x33FFFFFF)
            }
        }
    }

    private fun styleRecButton() {
        recBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (recording) dp(10).toFloat() else dp(36).toFloat()
            setColor(0xFFE53935.toInt())
            setStroke(dp(4), Color.WHITE)
        }
        flipBtn.alpha = if (recording) 0.3f else 1f
        if (::rotBtn.isInitialized) updateRotLabel()
        updateMirLabel()
    }

    // ---------------- Video rotation (fixes upside-down / sideways files) ----------------

    private fun prefKey() = if (facing == CameraCharacteristics.LENS_FACING_FRONT) "rot_front" else "rot_back"

    private fun rotOffset() = getSharedPreferences("studiocam", MODE_PRIVATE).getInt(prefKey(), 0)

    private fun videoHint() = (camera.sensorOrientation + rotOffset()) % 360

    private fun updateRotLabel() {
        rotBtn.text = "ROT\n" + rotOffset() + "\u00B0"
        rotBtn.alpha = if (recording) 0.3f else 1f
    }

    private fun cycleRotation() {
        if (recording || saving) return
        val next = (rotOffset() + 90) % 360
        getSharedPreferences("studiocam", MODE_PRIVATE).edit().putInt(prefKey(), next).apply()
        updateRotLabel()
        Toast.makeText(this, "Saved video rotation offset: $next\u00B0 (record a short test)", Toast.LENGTH_SHORT).show()
    }

    // ---------------- Front camera mirror ----------------

    private fun mirrorOn() = getSharedPreferences("studiocam", MODE_PRIVATE).getBoolean("mirror_front", true)

    private fun updateMirLabel() {
        if (!::mirBtn.isInitialized) return
        mirBtn.text = "MIR\n" + (if (mirrorOn()) "ON" else "OFF")
        val front = facing == CameraCharacteristics.LENS_FACING_FRONT
        mirBtn.alpha = if (recording || !front) 0.3f else 1f
    }

    private fun toggleMirror() {
        if (recording || saving || facing != CameraCharacteristics.LENS_FACING_FRONT) return
        val v = !mirrorOn()
        getSharedPreferences("studiocam", MODE_PRIVATE).edit().putBoolean("mirror_front", v).apply()
        updateMirLabel()
        Toast.makeText(this, if (v) "Front video mirrored" else "Front video not mirrored", Toast.LENGTH_SHORT).show()
    }

    // ---------------- Camera / recording ----------------

    private fun hasPermissions() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun tryOpenCamera() {
        if (!surfaceReady || cameraOpen || !hasPermissions()) return
        cameraOpen = true
        camera.open(facing, surfaceView.holder.surface) { msg ->
            runOnUiThread {
                cameraOpen = false
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun switchCamera() {
        if (recording || saving) return
        camera.close()
        cameraOpen = false
        facing = if (facing == CameraCharacteristics.LENS_FACING_BACK)
            CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        updateRotLabel()
        updateMirLabel()
        tryOpenCamera()
    }

    private fun toggleRecording() {
        if (saving) return
        if (recording) stopRecording() else startRecording()
    }

    private fun startRecording() {
        if (!hasPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (!surfaceReady || !cameraOpen) return
        try {
            recorder.start(surfaceView.holder.surface, videoHint(), mirrorOn())
            recording = true
            startedAtMs = SystemClock.elapsedRealtime()
            styleRecButton()
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot start: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopRecording() {
        if (!recording) return
        recording = false
        saving = true
        styleRecButton()
        timerText.text = "Saving..."
        levelFill.layoutParams.width = 0
        levelFill.requestLayout()
        recorder.stop(surfaceView.holder.surface) { ok ->
            runOnUiThread {
                saving = false
                timerText.text = "00:00"
                if (!surfaceReady) {
                    camera.close()
                    cameraOpen = false
                }
                Toast.makeText(
                    this,
                    if (ok) "Saved to Movies/StudioCam" else "Recording failed",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) tryOpenCamera()
        else Toast.makeText(this, "Camera and microphone permissions are required", Toast.LENGTH_LONG).show()
    }

    override fun onPause() {
        super.onPause()
        if (recording) stopRecording()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        tryOpenCamera()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        if (!recording && !saving) {
            camera.close()
            cameraOpen = false
        } else {
            // Recording is being finalized; the camera is closed once saving finishes via reopen logic.
            cameraOpen = false
        }
    }
}
