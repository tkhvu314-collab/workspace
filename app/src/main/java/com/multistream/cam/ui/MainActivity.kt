package com.multistream.cam.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.multistream.cam.R
import com.multistream.cam.engine.DestConfig
import com.multistream.cam.engine.Settings
import com.multistream.cam.engine.StreamEngine
import com.multistream.cam.engine.StreamService

class MainActivity : AppCompatActivity() {

    private lateinit var preview: SurfaceView
    private lateinit var overlay: CropOverlayView
    private lateinit var timer: TextView
    private lateinit var statusText: TextView
    private lateinit var btnLive: MaterialButton
    private lateinit var btnSettings: MaterialButton
    private lateinit var btnTrack: MaterialButton
    private lateinit var btnCenter: MaterialButton

    private val ui = Handler(Looper.getMainLooper())
    private var configs: List<DestConfig> = emptyList()
    private var resumed = false

    private val ticker = object : Runnable {
        override fun run() {
            updateStatus()
            ui.postDelayed(this, 500)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) = updateRotation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        preview = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        timer = findViewById(R.id.timer)
        statusText = findViewById(R.id.statusText)
        btnLive = findViewById(R.id.btnLive)
        btnSettings = findViewById(R.id.btnSettings)
        btnTrack = findViewById(R.id.btnTrack)
        btnCenter = findViewById(R.id.btnCenter)

        StreamEngine.init(this)
        StreamEngine.onError = { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                StreamEngine.setPreviewSurface(holder.surface, w, h)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                StreamEngine.setPreviewSurface(null, 0, 0)
            }
        })

        btnSettings.setOnClickListener {
            if (!StreamEngine.isLive) startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnLive.setOnClickListener { onLiveClicked() }
        btnTrack.setOnClickListener {
            StreamEngine.crop.autoTrack = !StreamEngine.crop.autoTrack
            if (StreamEngine.crop.autoTrack) {
                StreamEngine.crop.targetX = Float.NaN
                StreamEngine.crop.targetY = Float.NaN
                Toast.makeText(this, "המסגרת תעקוב אחרי הפנים של מי שמצולם", Toast.LENGTH_SHORT).show()
            }
            updateButtons()
        }
        btnCenter.setOnClickListener {
            StreamEngine.crop.apply { autoTrack = false; centerX = 0.5f; centerY = 0.5f; scale = 1f }
            updateButtons()
        }
        overlay.onUserMoved = {
            if (StreamEngine.crop.autoTrack) {
                StreamEngine.crop.autoTrack = false
                updateButtons()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (StreamEngine.isLive) {
                    Toast.makeText(this@MainActivity, "השידור פעיל – לחץ עצור לפני יציאה", Toast.LENGTH_SHORT).show()
                } else {
                    finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        configs = Settings.loadAll(this)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, ui)
        updateRotation()
        if (hasPermissions()) StreamEngine.startCamera(configs) else requestPermissions()
        updateButtons()
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        ui.removeCallbacks(ticker)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        if (!StreamEngine.isLive && !StreamEngine.isStopping) StreamEngine.stopCamera()
    }

    @Suppress("DEPRECATION")
    private fun updateRotation() {
        val deg = windowManager.defaultDisplay.rotation * 90
        StreamEngine.rotation = (360 - deg) % 360
    }

    // ------------------------------------------------------------------ permissions

    private fun neededPermissions(): Array<String> {
        val p = arrayListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT < 29) p += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return p.toTypedArray()
    }

    private fun hasPermissions(): Boolean = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        requestPermissions(neededPermissions(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) {
            if (resumed) StreamEngine.startCamera(configs)
        } else {
            Toast.makeText(this, "צריך הרשאה למצלמה ולמיקרופון", Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------ live

    private fun onLiveClicked() {
        if (StreamEngine.isStopping) return
        if (StreamEngine.isLive) {
            AlertDialog.Builder(this)
                .setMessage("לעצור את השידור וההקלטה?")
                .setPositiveButton("עצור") { _, _ -> stopLive() }
                .setNegativeButton("ביטול", null)
                .show()
            return
        }
        if (!hasPermissions()) { requestPermissions(); return }
        configs = Settings.loadAll(this)
        StreamEngine.startCamera(configs)
        StreamService.start(this)
        if (!StreamEngine.startLive(configs)) {
            StreamService.stop(this)
        }
        updateButtons()
    }

    private fun stopLive() {
        btnLive.isEnabled = false
        btnLive.text = "שומר..."
        StreamEngine.stopLive {
            StreamService.stop(this)
            btnLive.isEnabled = true
            updateButtons()
            if (configs.any { it.enabled && !it.type.isRtmp }) {
                Toast.makeText(this, "הסרטון נשמר בגלריה (Movies/MultiStreamCam)", Toast.LENGTH_LONG).show()
            }
            if (!resumed) StreamEngine.stopCamera()
        }
    }

    // ------------------------------------------------------------------ UI

    private fun updateButtons() {
        val live = StreamEngine.isLive
        if (!StreamEngine.isStopping) btnLive.text = getString(if (live) R.string.stop else R.string.go_live)
        btnLive.setBackgroundColor(if (live) 0xFF555555.toInt() else 0xFFD32F2F.toInt())
        btnSettings.isEnabled = !live
        btnSettings.alpha = if (live) 0.4f else 1f
        val portraits = configs.filter { it.enabled && it.portrait }
        val hasPortrait = portraits.isNotEmpty()
        overlay.showCrop = hasPortrait
        overlay.labels = "לאורך: " + portraits.joinToString(", ") { it.type.label }
        btnTrack.visibility = if (hasPortrait) View.VISIBLE else View.GONE
        btnCenter.visibility = if (hasPortrait) View.VISIBLE else View.GONE
        btnTrack.text = getString(if (StreamEngine.crop.autoTrack) R.string.tracking_on else R.string.tracking_off)
        btnTrack.setBackgroundColor(if (StreamEngine.crop.autoTrack) 0xCC2E7D32.toInt() else 0xCC333333.toInt())
    }

    private fun updateStatus() {
        val sb = StringBuilder()
        if (StreamEngine.isLive) {
            val sec = (SystemClock.elapsedRealtime() - StreamEngine.liveStartMs) / 1000
            timer.text = "🔴 %02d:%02d:%02d".format(sec / 3600, (sec / 60) % 60, sec % 60)
            for (e in StreamEngine.liveEntries) {
                val mark = if (e.sink.hasError()) "⚠ " else ""
                sb.append(mark).append(e.cfg.type.label).append(": ").append(e.sink.status()).append('\n')
            }
            StreamEngine.audioError?.let { sb.append("⚠ ").append(it).append('\n') }
        } else {
            val size = StreamEngine.cameraSize
            timer.text = if (size != null) "מצלמה ${size.width}x${size.height} • ${StreamEngine.cameraFps}fps" else "מצלמה..."
            val enabled = configs.filter { it.enabled }
            if (enabled.isEmpty()) sb.append("לא נבחרו יעדים – לחץ הגדרות")
            for (c in enabled) {
                sb.append(c.type.label).append(": ").append(c.summary())
                if (c.type.isRtmp && c.key.isBlank() && c.type.name != "CUSTOM") sb.append(" ⚠ חסר מפתח")
                sb.append('\n')
            }
        }
        statusText.text = sb.toString().trimEnd()
    }
}
