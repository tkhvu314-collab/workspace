package com.multistream.cam.ui

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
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
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.multistream.cam.R
import com.multistream.cam.engine.BITRATE_OPTIONS
import com.multistream.cam.engine.DestConfig
import com.multistream.cam.engine.DestType
import com.multistream.cam.engine.FPS_OPTIONS
import com.multistream.cam.engine.QUALITIES
import com.multistream.cam.engine.Settings
import com.multistream.cam.engine.SinkState
import com.multistream.cam.engine.StreamEngine
import com.multistream.cam.engine.StreamService

class MainActivity : AppCompatActivity() {

    private class Card(
        val root: View, val icon: ImageView, val name: TextView,
        val detail: TextView, val status: TextView, val check: ImageView,
    )

    private lateinit var overlay: CropOverlayView
    private lateinit var livePill: TextView
    private lateinit var camInfo: TextView
    private lateinit var btnLive: View
    private lateinit var liveInner: View
    private lateinit var liveHalo: View
    private lateinit var liveLabel: TextView
    private lateinit var btnTrack: ImageView
    private lateinit var trackLabel: TextView
    private lateinit var trackBox: View
    private lateinit var monitorRow: LinearLayout
    private lateinit var btnMonitors: ImageView
    private var showMonitors = true
    private var monitorKey = ""
    private val monitorViews = LinkedHashMap<DestType, MonitorView>()
    private val enlarged = HashSet<DestType>()
    private lateinit var zoomMode: TextView
    private lateinit var zoomPresets: LinearLayout
    /** null = zoom / move applies to everything; otherwise only to this destination. */
    private var selectedDest: DestType? = null
    private var zoomKey = ""
    private var zoomValues = floatArrayOf()

    // panel
    private lateinit var panel: View
    private lateinit var panelIcon: ImageView
    private lateinit var panelTitle: TextView
    private lateinit var panelSubtitle: TextView
    private lateinit var panelEnabled: SwitchMaterial
    private lateinit var orientGroup: MaterialButtonToggleGroup
    private lateinit var qualityGroup: ChipGroup
    private lateinit var fpsGroup: ChipGroup
    private lateinit var bitrateSlider: Slider
    private lateinit var bitrateValue: TextView
    private lateinit var rtmpFields: View
    private lateinit var keyField: TextInputEditText
    private lateinit var urlField: TextInputEditText
    private lateinit var panelHint: TextView
    private lateinit var panelLocked: TextView
    private lateinit var panelAction: MaterialButton
    private var panelType: DestType? = null
    private var binding = false

    private val cards = HashMap<DestType, Card>()
    private val ui = Handler(Looper.getMainLooper())
    private var configs: MutableMap<DestType, DestConfig> = LinkedHashMap()
    private var resumed = false
    private var haloAnim: ValueAnimator? = null

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 500)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) = updateRotation()
    }

    // ================================================================== lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        overlay = findViewById(R.id.overlay)
        livePill = findViewById(R.id.livePill)
        camInfo = findViewById(R.id.camInfo)
        btnLive = findViewById(R.id.btnLive)
        liveInner = findViewById(R.id.liveInner)
        liveHalo = findViewById(R.id.liveHalo)
        liveLabel = findViewById(R.id.liveLabel)
        btnTrack = findViewById(R.id.btnTrack)
        trackLabel = findViewById(R.id.trackLabel)
        trackBox = findViewById(R.id.trackBox)
        monitorRow = findViewById(R.id.monitorRow)
        btnMonitors = findViewById(R.id.btnMonitors)
        btnMonitors.setOnClickListener {
            showMonitors = !showMonitors
            btnMonitors.setBackgroundResource(if (showMonitors) R.drawable.bg_round_btn_on else R.drawable.bg_round_btn)
            refresh()
        }

        StreamEngine.init(this)
        StreamEngine.onError = { msg -> toast(msg) }
        loadConfigs()

        findViewById<SurfaceView>(R.id.preview).holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) =
                StreamEngine.setPreviewSurface(holder.surface, w, h)
            override fun surfaceDestroyed(holder: SurfaceHolder) = StreamEngine.setPreviewSurface(null, 0, 0)
        })

        buildCards()
        setupPanel()
        findViewById<View>(R.id.btnHelp).setOnClickListener { GuideActivity.open(this) }
        GuideActivity.showOnFirstRun(this)

        btnLive.setOnClickListener { onLiveClicked() }
        btnTrack.setOnClickListener {
            StreamEngine.autoTrack = !StreamEngine.autoTrack
            if (StreamEngine.autoTrack) {
                StreamEngine.trackTarget.x = Float.NaN; StreamEngine.trackTarget.y = Float.NaN
                toast("המסגרות יעקבו אחרי הפנים של מי שמצולם")
            }
            refresh()
        }
        findViewById<View>(R.id.btnCenter).setOnClickListener {
            StreamEngine.autoTrack = false
            val sel = selectedDest
            if (sel != null) StreamEngine.cropOrNull(sel)?.reset()
            else DestType.entries.forEach { StreamEngine.cropOrNull(it)?.reset() }
            refresh()
        }
        zoomMode = findViewById(R.id.zoomMode)
        zoomPresets = findViewById(R.id.zoomPresets)
        zoomMode.setOnClickListener {
            if (selectedDest != null) selectDest(null)
            else toast("לזום על יעד אחד בלבד – לחץ על התצוגה שלו למטה (או על המסגרת שלו)")
        }
        overlay.onPinch = { f -> setZoom(currentZoom() * f) }
        overlay.onSelect = { t -> selectDest(t) }
        overlay.onUserMoved = {
            if (StreamEngine.autoTrack) { StreamEngine.autoTrack = false; refresh() }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    panelType != null -> closePanel()
                    StreamEngine.isLive -> toast("השידור פעיל – עצור לפני יציאה")
                    else -> finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, ui)
        updateRotation()
        if (hasPermissions()) restartCameraIfIdle() else requestPermissions(neededPermissions(), 1)
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        ui.removeCallbacks(ticker)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        if (!StreamEngine.isLive && !StreamEngine.isStopping) StreamEngine.stopCamera()
    }

    private fun loadConfigs() {
        configs.clear()
        Settings.loadAll(this).forEach { configs[it.type] = it }
    }

    private fun restartCameraIfIdle() {
        if (!StreamEngine.isLive && hasPermissions()) StreamEngine.startCamera(configs.values.toList())
    }

    @Suppress("DEPRECATION")
    private fun updateRotation() {
        val deg = windowManager.defaultDisplay.rotation * 90
        StreamEngine.rotation = (360 - deg) % 360
    }

    // ================================================================== permissions

    private fun neededPermissions(): Array<String> {
        val p = arrayListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT < 29) p += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return p.toTypedArray()
    }

    private fun hasPermissions(): Boolean = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) {
            if (resumed) restartCameraIfIdle()
        } else toast("צריך הרשאה למצלמה ולמיקרופון")
    }

    // ================================================================== destination cards

    private fun buildCards() {
        val column = findViewById<LinearLayout>(R.id.destColumn)
        for (t in DestType.entries) {
            val v = layoutInflater.inflate(R.layout.item_dest_card, column, false)
            column.addView(v)
            val card = Card(
                v, v.findViewById(R.id.icon), v.findViewById(R.id.name),
                v.findViewById(R.id.detail), v.findViewById(R.id.status), v.findViewById(R.id.check),
            )
            card.icon.setImageResource(iconFor(t))
            card.name.text = t.label
            v.setOnClickListener { if (panelType == t) closePanel() else openPanel(t) }
            card.check.setOnClickListener {
                val c = configs[t]!!
                updateConfig(c.copy(enabled = !c.enabled))
            }
            cards[t] = card
        }
    }

    private fun refreshCards() {
        val now = SystemClock.elapsedRealtime()
        for ((t, card) in cards) {
            val c = configs[t] ?: continue
            val e = StreamEngine.entry(t)
            card.detail.text = shortDetail(c)
            card.check.setImageResource(if (c.enabled) R.drawable.ic_check else 0)
            card.check.setBackgroundResource(if (c.enabled) R.drawable.bg_check_on else R.drawable.bg_check_off)

            val (text, color) = when {
                StreamEngine.isStopping(t) -> "שומר..." to AMBER
                e != null -> when (e.sink.state()) {
                    SinkState.ACTIVE -> {
                        val tag = if (t.isRtmp) "● LIVE" else "● REC"
                        "$tag ${duration(now - e.startMs)} • ${e.sink.status()}" to LIVE_RED
                    }
                    SinkState.STARTING -> (if (t.isRtmp) "◌ מתחבר..." else "◌ מתכונן...") to AMBER
                    SinkState.ERROR -> "⚠ ${e.sink.status()}" to AMBER
                }
                t.isRtmp && c.key.isBlank() && t != DestType.CUSTOM -> "⚠ חסר מפתח" to AMBER
                c.enabled -> "✓ נבחר" to READY_GREEN
                else -> "כבוי" to Color.argb(140, 255, 255, 255)
            }
            card.status.text = text
            card.status.setTextColor(color)

            val bg = GradientDrawable().apply {
                cornerRadius = dp(18f)
                setColor(if (e != null) Color.argb(200, 40, 10, 16) else Color.argb(184, 19, 19, 24))
                val strokeColor = when {
                    e != null && e.sink.state() == SinkState.ACTIVE -> LIVE_RED
                    panelType == t -> Color.WHITE
                    c.enabled -> Color.argb(110, 255, 255, 255)
                    else -> Color.argb(40, 255, 255, 255)
                }
                setStroke(dp(if (e != null || panelType == t) 2f else 1f).toInt(), strokeColor)
            }
            card.root.background = bg
            card.root.alpha = if (c.enabled || e != null || panelType == t) 1f else 0.6f
        }
    }

    // ================================================================== panel

    private fun setupPanel() {
        panel = findViewById(R.id.panel)
        panelIcon = panel.findViewById(R.id.panelIcon)
        panelTitle = panel.findViewById(R.id.panelTitle)
        panelSubtitle = panel.findViewById(R.id.panelSubtitle)
        panelEnabled = panel.findViewById(R.id.panelEnabled)
        orientGroup = panel.findViewById(R.id.orientGroup)
        qualityGroup = panel.findViewById(R.id.qualityGroup)
        fpsGroup = panel.findViewById(R.id.fpsGroup)
        bitrateSlider = panel.findViewById(R.id.bitrateSlider)
        bitrateValue = panel.findViewById(R.id.bitrateValue)
        rtmpFields = panel.findViewById(R.id.rtmpFields)
        keyField = panel.findViewById(R.id.keyField)
        urlField = panel.findViewById(R.id.urlField)
        panelHint = panel.findViewById(R.id.panelHint)
        panelLocked = panel.findViewById(R.id.panelLocked)
        panelAction = panel.findViewById(R.id.panelAction)

        QUALITIES.forEachIndexed { i, q ->
            qualityGroup.addView(makeChip(1000 + i, when (q) { 2160 -> "4K"; 1440 -> "2K"; else -> "${q}p" }))
        }
        FPS_OPTIONS.forEachIndexed { i, f -> fpsGroup.addView(makeChip(2000 + i, "$f")) }
        bitrateSlider.valueTo = (BITRATE_OPTIONS.size - 1).toFloat()

        panel.findViewById<View>(R.id.panelClose).setOnClickListener { closePanel() }
        panelEnabled.setOnCheckedChangeListener { _, on -> edit { it.copy(enabled = on) } }
        orientGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) edit { it.copy(portrait = id == R.id.optPortrait) }
        }
        qualityGroup.setOnCheckedStateChangeListener { _, ids ->
            ids.firstOrNull()?.let { id -> edit { it.copy(quality = QUALITIES[id - 1000]) } }
        }
        fpsGroup.setOnCheckedStateChangeListener { _, ids ->
            ids.firstOrNull()?.let { id -> edit { it.copy(fps = FPS_OPTIONS[id - 2000]) } }
        }
        bitrateSlider.addOnChangeListener { _, v, fromUser ->
            if (fromUser) edit { it.copy(bitrateMbps = BITRATE_OPTIONS[v.toInt()]) }
        }
        val tw = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                edit { it.copy(key = keyField.text?.toString() ?: "", url = urlField.text?.toString() ?: "") }
            }
        }
        keyField.addTextChangedListener(tw)
        urlField.addTextChangedListener(tw)
        panelAction.setOnClickListener { onPanelAction() }
        panel.findViewById<View>(R.id.btnGetKey).setOnClickListener {
            panelType?.let { t ->
                when (t) {
                    DestType.FACEBOOK -> GuideActivity.openUrl(this, GuideActivity.FACEBOOK_URL)
                    DestType.YOUTUBE -> GuideActivity.openUrl(this, GuideActivity.YOUTUBE_URL)
                    else -> GuideActivity.open(this, t.key)
                }
                if (t == DestType.FACEBOOK || t == DestType.YOUTUBE) {
                    toast("העתק את מפתח השידור (Stream key), חזור לכאן ולחץ \"הדבק\"")
                }
            }
        }
        panel.findViewById<View>(R.id.btnPaste).setOnClickListener {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            val txt = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (txt.isNullOrEmpty()) {
                toast("אין כלום בהעתקה – קודם העתק את המפתח")
            } else if (txt.startsWith("rtmp", ignoreCase = true)) {
                urlField.setText(txt)
                toast("הודבקה כתובת שרת")
            } else {
                keyField.setText(txt)
                toast("✓ המפתח הודבק")
            }
        }
        panel.findViewById<View>(R.id.panelHelp).setOnClickListener {
            panelType?.let { GuideActivity.open(this, it.key) }
        }
    }

    private fun makeChip(id: Int, label: String): Chip = Chip(this).apply {
        this.id = id
        text = label
        isCheckable = true
        isCheckedIconVisible = false
        setTextColor(Color.WHITE)
        chipBackgroundColor = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(ACCENT, Color.argb(40, 255, 255, 255))
        )
        chipStrokeWidth = 0f
        textSize = 13f
    }

    private fun openPanel(t: DestType) {
        val wasOpen = panelType != null
        panelType = t
        bindPanel()
        if (!wasOpen) {
            panel.visibility = View.VISIBLE
            val dir = if (panel.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1 else -1
            panel.translationX = dir * dp(360f)
            panel.alpha = 0f
            panel.animate().translationX(0f).alpha(1f).setDuration(220)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        refresh()
    }

    private fun closePanel() {
        if (panelType == null) return
        panelType = null
        currentFocus?.clearFocus()
        val dir = if (panel.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1 else -1
        panel.animate().translationX(dir * dp(360f)).alpha(0f).setDuration(180)
            .withEndAction { panel.visibility = View.GONE }.start()
        refresh()
    }

    /** Fills the panel from the config without triggering change listeners. */
    private fun bindPanel() {
        val t = panelType ?: return
        val c = configs[t] ?: return
        binding = true
        panelIcon.setImageResource(iconFor(t))
        panelTitle.text = t.label
        panelEnabled.isChecked = c.enabled
        orientGroup.check(if (c.portrait) R.id.optPortrait else R.id.optLandscape)
        qualityGroup.check(1000 + QUALITIES.indexOf(c.quality).coerceAtLeast(0))
        fpsGroup.check(2000 + FPS_OPTIONS.indexOf(c.fps).coerceAtLeast(0))
        bitrateSlider.value = BITRATE_OPTIONS.indexOf(c.bitrateMbps).coerceAtLeast(0).toFloat()
        rtmpFields.visibility = if (t.isRtmp) View.VISIBLE else View.GONE
        panel.findViewById<View>(R.id.panelHelp).visibility = if (t.isRtmp) View.VISIBLE else View.GONE
        panel.findViewById<MaterialButton>(R.id.btnGetKey).apply {
            backgroundTintList = ColorStateList.valueOf(
                when (t) {
                    DestType.FACEBOOK -> Color.rgb(0x18, 0x77, 0xF2)
                    DestType.YOUTUBE -> Color.rgb(0xFF, 0x00, 0x33)
                    else -> Color.rgb(0x7C, 0x4D, 0xFF)
                }
            )
            text = if (t == DestType.CUSTOM) "📖 איך מגדירים שרת נוסף?" else "🔑 להעתקת המפתח לחץ כאן"
        }
        if (keyField.text?.toString() != c.key) keyField.setText(c.key)
        if (urlField.text?.toString() != c.url) urlField.setText(c.url)
        panelHint.text = hintFor(t)
        binding = false
        updatePanelState()
    }

    /** Parts of the panel that change while live (lock, action button, summary). */
    private fun updatePanelState() {
        val t = panelType ?: return
        val c = configs[t] ?: return
        val active = StreamEngine.entry(t) != null
        val stopping = StreamEngine.isStopping(t)
        panelSubtitle.text = "${c.width}x${c.height} • ${c.fps}fps • ${"%.1f".format(c.bitrate / 1e6)} Mbps"
        bitrateValue.text = if (c.bitrateMbps == 0) "אוטומטי (${"%.1f".format(c.bitrate / 1e6)} Mbps)" else "${c.bitrateMbps} Mbps"
        val editable = !active && !stopping
        listOf<View>(orientGroup, qualityGroup, fpsGroup, bitrateSlider, keyField, urlField).forEach {
            setEnabledDeep(it, editable)
        }
        panelLocked.visibility = if (active) View.VISIBLE else View.GONE

        val verb = if (t.isRtmp) "שדר" else "הקלט"
        when {
            stopping -> {
                panelAction.text = "שומר..."
                panelAction.isEnabled = false
            }
            active -> {
                panelAction.isEnabled = true
                panelAction.text = if (t.isRtmp) "עצור שידור ל${shortName(t)}" else "עצור הקלטה"
                panelAction.setIconResource(R.drawable.ic_stop)
                panelAction.backgroundTintList = ColorStateList.valueOf(Color.rgb(70, 70, 78))
            }
            else -> {
                panelAction.isEnabled = true
                panelAction.text = if (StreamEngine.isLive) "$verb גם ל${shortName(t)} עכשיו" else "$verb רק ל${shortName(t)}"
                if (!t.isRtmp) panelAction.text = if (StreamEngine.isLive) "התחל הקלטה עכשיו" else "הקלט רק לטלפון"
                panelAction.setIconResource(R.drawable.ic_play)
                panelAction.backgroundTintList = ColorStateList.valueOf(ACCENT)
            }
        }
    }

    private fun setEnabledDeep(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.45f
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) v.getChildAt(i).isEnabled = on
    }

    private fun edit(f: (DestConfig) -> DestConfig) {
        if (binding) return
        val t = panelType ?: return
        val c = configs[t] ?: return
        updateConfig(f(c))
    }

    private fun updateConfig(c: DestConfig) {
        configs[c.type] = c
        Settings.save(this, c)
        if (panelType == c.type) {
            binding = true
            panelEnabled.isChecked = c.enabled
            binding = false
            updatePanelState()
        }
        restartCameraIfIdle()
        refresh()
    }

    private fun onPanelAction() {
        val t = panelType ?: return
        if (StreamEngine.entry(t) != null) {
            StreamEngine.stopDest(t) { afterStop() }
            refresh()
            return
        }
        if (!hasPermissions()) { requestPermissions(neededPermissions(), 1); return }
        val c = configs[t]!!
        if (!c.enabled) updateConfig(c.copy(enabled = true))
        restartCameraIfIdle()
        StreamService.start(this)
        if (!StreamEngine.startDest(configs[t]!!) && !StreamEngine.isLive) StreamService.stop(this)
        refresh()
    }

    // ================================================================== big live button

    private fun onLiveClicked() {
        if (StreamEngine.isLive) {
            AlertDialog.Builder(this)
                .setTitle("לעצור הכל?")
                .setMessage("כל השידורים וההקלטה ייעצרו.")
                .setPositiveButton("עצור") { _, _ ->
                    StreamEngine.stopAll { afterStop() }
                    refresh()
                }
                .setNegativeButton("ביטול", null)
                .show()
            return
        }
        if (StreamEngine.isStopping) return
        if (!hasPermissions()) { requestPermissions(neededPermissions(), 1); return }
        val enabled = configs.values.filter { it.enabled }
        if (enabled.isEmpty()) {
            toast("בחר לפחות יעד אחד (סמן ✓ על כרטיס)")
            return
        }
        restartCameraIfIdle()
        StreamService.start(this)
        var ok = 0
        for (c in enabled) if (StreamEngine.startDest(c)) ok++
        if (ok == 0) StreamService.stop(this)
        refresh()
    }

    private fun afterStop() {
        if (!StreamEngine.isLive && !StreamEngine.isStopping) {
            StreamService.stop(this)
            if (!resumed) StreamEngine.stopCamera()
        }
        if (!StreamEngine.isLive) toastIfRecorded()
        refresh()
    }

    private var lastRecordToastMs = 0L
    private fun toastIfRecorded() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecordToastMs > 3000 && configs[DestType.RECORD]?.enabled == true) {
            lastRecordToastMs = now
            toast("הסרטון נשמר בגלריה (Movies/MultiStreamCam)")
        }
    }

    // ================================================================== refresh

    private fun refresh() {
        val live = StreamEngine.isLive
        // top bar
        if (live) {
            livePill.visibility = View.VISIBLE
            livePill.text = "LIVE  ${duration(SystemClock.elapsedRealtime() - StreamEngine.liveStartMs)}"
        } else livePill.visibility = View.GONE
        val size = StreamEngine.cameraSize
        val audioErr = StreamEngine.audioError
        camInfo.text = when {
            audioErr != null -> "⚠ $audioErr"
            size != null -> "📷 ${resLabel(size.height)} • ${StreamEngine.cameraFps}fps"
            else -> "📷 ..."
        }

        // live button
        liveInner.setBackgroundResource(if (live) R.drawable.live_inner_stop else R.drawable.live_inner_idle)
        val innerSize = dp(if (live) 34f else 58f).toInt()
        liveInner.layoutParams = liveInner.layoutParams.apply { width = innerSize; height = innerSize }
        liveLabel.text = when {
            StreamEngine.isStopping && !live -> "שומר..."
            live -> "עצור הכל"
            else -> "שדר"
        }
        if (live && haloAnim == null) {
            haloAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1400
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    val f = it.animatedValue as Float
                    liveHalo.scaleX = 1f + f * 0.45f
                    liveHalo.scaleY = 1f + f * 0.45f
                    liveHalo.alpha = 0.8f * (1f - f)
                }
                start()
            }
        } else if (!live && haloAnim != null) {
            haloAnim?.cancel(); haloAnim = null
            liveHalo.alpha = 0f
        }

        // each destination's window + tracking
        val visible = visibleDests()
        if (selectedDest != null && visible.none { it.type == selectedDest }) selectedDest = null
        val frames = visible.mapNotNull { c ->
            val crop = StreamEngine.crop(c.type, c.portrait)
            if (!crop.isFull() || c.type == selectedDest) CropOverlayView.Frame(c.type, shortName(c.type), crop) else null
        }
        overlay.frames = frames
        overlay.selected = selectedDest
        val tracking = StreamEngine.autoTrack
        overlay.tracking = tracking
        trackBox.visibility = if (frames.any { !it.crop.isFull() }) View.VISIBLE else View.GONE
        btnTrack.setBackgroundResource(if (tracking) R.drawable.bg_round_btn_on else R.drawable.bg_round_btn)
        trackLabel.text = if (tracking) "מעקב פועל" else "מעקב"

        refreshCards()
        refreshMonitors()
        refreshZoom()
        updatePanelState()
    }

    // ================================================================== zoom

    /** Destinations that are on (selected or currently live), with their current config. */
    private fun visibleDests(): List<DestConfig> = DestType.entries.mapNotNull { t ->
        StreamEngine.entry(t)?.cfg ?: configs[t]?.takeIf { it.enabled }
    }

    private fun selectDest(t: DestType?) {
        selectedDest = t
        if (t != null) toast("זום ותזוזה רק על ${shortName(t)}. ללחוץ \"הכל\" למעלה כדי לחזור")
        refresh()
    }

    private fun selectedCrop() = selectedDest?.let { t ->
        visibleDests().firstOrNull { it.type == t }?.let { StreamEngine.crop(t, it.portrait) }
    }

    private fun currentZoom(): Float = selectedCrop()?.zoom ?: StreamEngine.zoom

    private fun setZoom(z: Float) {
        val c = selectedCrop()
        if (c != null) c.zoom = z else StreamEngine.setZoom(z)
        refreshZoom()
    }

    private fun refreshZoom() {
        val sel = selectedDest
        zoomMode.text = if (sel != null) "🎯 ${shortName(sel)}  ✕" else "🎯 הכל"
        zoomMode.setTextColor(if (sel != null) Color.rgb(0xFF, 0xD5, 0x4F) else Color.WHITE)

        val values = if (sel != null) {
            floatArrayOf(1f, 1.5f, 2f, 3f, 4f)
        } else {
            val min = StreamEngine.zoomMin
            val max = StreamEngine.zoomMax
            val list = ArrayList<Float>()
            if (min < 0.95f) list += min
            list += 1f
            for (p in floatArrayOf(2f, 4f, 8f)) if (p <= max + 0.01f) list += p
            if (list.size == 1 && max > 1.2f) list += max
            list.toFloatArray()
        }
        val key = values.joinToString() + sel?.name
        if (key != zoomKey) {
            zoomKey = key
            zoomValues = values
            zoomPresets.removeAllViews()
            for (v in values) {
                val tv = TextView(this).apply {
                    gravity = android.view.Gravity.CENTER
                    textSize = 12f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    minWidth = dp(38f).toInt()
                    setPadding(dp(6f).toInt(), 0, dp(6f).toInt(), 0)
                    setOnClickListener { setZoom(v) }
                }
                zoomPresets.addView(tv, LinearLayout.LayoutParams(-2, dp(34f).toInt()).apply {
                    marginStart = dp(2f).toInt(); marginEnd = dp(2f).toInt()
                })
            }
        }
        // Highlight the preset we are at (or just passed), showing the exact value on it.
        val z = currentZoom()
        var sel = 0
        for (i in zoomValues.indices) if (zoomValues[i] <= z + 0.04f) sel = i
        for (i in zoomValues.indices) {
            val tv = zoomPresets.getChildAt(i) as TextView
            val selected = i == sel
            val shown = if (selected) z else zoomValues[i]
            tv.text = zoomLabel(shown)
            tv.setTextColor(if (selected) Color.BLACK else Color.WHITE)
            tv.background = if (selected) GradientDrawable().apply {
                cornerRadius = dp(17f); setColor(Color.rgb(0xFF, 0xD5, 0x4F))
            } else null
        }
    }

    private fun zoomLabel(z: Float): String {
        val r = Math.round(z * 10) / 10f
        return if (r == r.toInt().toFloat()) "${r.toInt()}x" else "${r}x"
    }

    /** One live window per selected / active destination, showing exactly what it receives. */
    private fun refreshMonitors() {
        val wanted = if (!showMonitors) emptyList() else DestType.entries.mapNotNull { t ->
            val c = StreamEngine.entry(t)?.cfg ?: configs[t]?.takeIf { it.enabled }
            c?.let { t to it.portrait }
        }
        val key = wanted.joinToString()
        if (key != monitorKey) {
            monitorKey = key
            monitorViews.values.forEach { it.detach() }
            monitorRow.removeAllViews()
            monitorViews.clear()
            for ((t, portrait) in wanted) {
                val mv = MonitorView(this, t, portrait, shortName(t))
                mv.setEnlarged(t in enlarged)
                mv.setOnClickListener { selectDest(if (selectedDest == t) null else t) }
                mv.setOnLongClickListener {
                    if (!enlarged.add(t)) enlarged.remove(t)
                    mv.setEnlarged(t in enlarged)
                    true
                }
                monitorRow.addView(mv)
                monitorViews[t] = mv
            }
        }
        for ((t, mv) in monitorViews) {
            val e = StreamEngine.entry(t)
            val active = e != null && e.sink.state() == SinkState.ACTIVE
            val tag = when {
                e == null -> ""
                active -> if (t.isRtmp) "● LIVE  " else "● REC  "
                else -> "◌ "
            }
            val z = StreamEngine.cropOrNull(t)?.zoom ?: 1f
            val zt = if (z > 1.05f) "  ${zoomLabel(z)}" else ""
            mv.setState(tag + shortName(t) + zt, e != null, if (active) LIVE_RED else AMBER, t == selectedDest)
        }
    }

    // ================================================================== helpers

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    }

    private fun resLabel(shortSide: Int) = when {
        shortSide >= 2160 -> "4K"
        shortSide >= 1440 -> "2K"
        else -> "${shortSide}p"
    }

    private fun shortDetail(c: DestConfig): String {
        val o = if (c.portrait) "9:16" else "16:9"
        return "$o · ${resLabel(c.quality)} · ${c.fps}fps"
    }

    private fun shortName(t: DestType) = when (t) {
        DestType.RECORD -> "טלפון"
        DestType.FACEBOOK -> "פייסבוק"
        DestType.YOUTUBE -> "יוטיוב"
        DestType.CUSTOM -> "RTMP"
    }

    private fun iconFor(t: DestType) = when (t) {
        DestType.RECORD -> R.drawable.ic_dest_record
        DestType.FACEBOOK -> R.drawable.ic_dest_facebook
        DestType.YOUTUBE -> R.drawable.ic_dest_youtube
        DestType.CUSTOM -> R.drawable.ic_dest_custom
    }

    private fun hintFor(t: DestType) = when (t) {
        DestType.RECORD -> "נשמר בגלריה בתיקייה Movies/MultiStreamCam. לסרטון ליוטיוב מומלץ 4K לרוחב."
        DestType.FACEBOOK -> "איפה מוצאים מפתח: פייסבוק ← Live Producer ← \"תוכנת שידור\" ← העתק Stream key. פייסבוק תומך עד 1080p."
        DestType.YOUTUBE -> "איפה מוצאים מפתח: YouTube Studio ← \"שידור חי\" ← Stream ← העתק מפתח שידור. יוטיוב תומך עד 4K."
        DestType.CUSTOM -> "כל שרת RTMP / RTMPS (למשל Twitch). אפשר להדביק כתובת מלאה כולל המפתח בשדה הכתובת."
    }

    companion object {
        private const val MIN_CROP_SCALE = 0.35f
        private val ACCENT = Color.rgb(0xFF, 0x2D, 0x55)
        private val LIVE_RED = Color.rgb(0xFF, 0x45, 0x6A)
        private val AMBER = Color.rgb(0xFF, 0xC1, 0x07)
        private val READY_GREEN = Color.rgb(0x69, 0xF0, 0xAE)
    }
}
