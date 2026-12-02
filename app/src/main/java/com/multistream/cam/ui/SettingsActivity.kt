package com.multistream.cam.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.multistream.cam.R
import com.multistream.cam.engine.BITRATE_OPTIONS
import com.multistream.cam.engine.DestConfig
import com.multistream.cam.engine.DestType
import com.multistream.cam.engine.FPS_OPTIONS
import com.multistream.cam.engine.QUALITIES
import com.multistream.cam.engine.Settings
import com.multistream.cam.engine.qualityLabel

class SettingsActivity : AppCompatActivity() {

    private val binders = ArrayList<() -> DestConfig>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val container = findViewById<LinearLayout>(R.id.container)
        for (t in DestType.entries) {
            val v = layoutInflater.inflate(R.layout.item_destination, container, false)
            container.addView(v)
            bind(v, Settings.load(this, t))
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    override fun onPause() {
        super.onPause()
        binders.forEach { Settings.save(this, it()) }
    }

    private fun bind(v: View, c: DestConfig) {
        val enabled = v.findViewById<SwitchMaterial>(R.id.enabled)
        val details = v.findViewById<View>(R.id.details)
        val orient = v.findViewById<RadioGroup>(R.id.orientation)
        val quality = v.findViewById<Spinner>(R.id.quality)
        val fps = v.findViewById<Spinner>(R.id.fps)
        val bitrate = v.findViewById<Spinner>(R.id.bitrate)
        val rtmp = v.findViewById<View>(R.id.rtmpFields)
        val url = v.findViewById<TextInputEditText>(R.id.url)
        val key = v.findViewById<TextInputEditText>(R.id.key)
        val hint = v.findViewById<TextView>(R.id.hint)
        val summary = v.findViewById<TextView>(R.id.summary)

        enabled.text = c.type.label
        enabled.isChecked = c.enabled
        details.visibility = if (c.enabled) View.VISIBLE else View.GONE
        (if (c.portrait) v.findViewById<RadioButton>(R.id.portrait) else v.findViewById<RadioButton>(R.id.landscape)).isChecked = true

        quality.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, QUALITIES.map { qualityLabel(it) })
        quality.setSelection(QUALITIES.indexOf(c.quality).coerceAtLeast(0))
        fps.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, FPS_OPTIONS.map { "$it fps" })
        fps.setSelection(FPS_OPTIONS.indexOf(c.fps).coerceAtLeast(0))
        bitrate.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            BITRATE_OPTIONS.map { if (it == 0) "אוטומטי (מומלץ)" else "$it Mbps" }
        )
        bitrate.setSelection(BITRATE_OPTIONS.indexOf(c.bitrateMbps).coerceAtLeast(0))

        rtmp.visibility = if (c.type.isRtmp) View.VISIBLE else View.GONE
        url.setText(c.url)
        key.setText(c.key)
        hint.text = when (c.type) {
            DestType.RECORD -> "נשמר בגלריה בתיקייה Movies/MultiStreamCam. לשמירה ליוטיוב מומלץ 4K לרוחב."
            DestType.FACEBOOK -> "בפייסבוק: Live Producer ← \"תוכנת שידור\" (Streaming software) ← העתק את מפתח השידור. פייסבוק תומך עד 1080p."
            DestType.YOUTUBE -> "ביוטיוב: YouTube Studio ← \"שידור חי\" ← Stream ← העתק את מפתח השידור. יוטיוב תומך עד 4K."
            DestType.CUSTOM -> "כל שרת RTMP / RTMPS (למשל Twitch או שרת אחר). אפשר להדביק כתובת מלאה כולל המפתח."
        }

        val read: () -> DestConfig = {
            c.copy(
                enabled = enabled.isChecked,
                portrait = orient.checkedRadioButtonId == R.id.portrait,
                quality = QUALITIES[quality.selectedItemPosition.coerceAtLeast(0)],
                fps = FPS_OPTIONS[fps.selectedItemPosition.coerceAtLeast(0)],
                bitrateMbps = BITRATE_OPTIONS[bitrate.selectedItemPosition.coerceAtLeast(0)],
                url = url.text?.toString() ?: "",
                key = key.text?.toString() ?: "",
            )
        }
        binders += read

        val refresh = {
            val cur = read()
            details.visibility = if (cur.enabled) View.VISIBLE else View.GONE
            var s = cur.summary()
            if (cur.type == DestType.FACEBOOK && cur.quality > 1080) s += "\n⚠ פייסבוק מגביל ל-1080p"
            if (cur.quality >= 2160 && cur.fps > 30) s += "\n⚠ 4K ב-60fps לא נתמך בכל הטלפונים"
            summary.text = s
        }
        refresh()
        enabled.setOnCheckedChangeListener { _, _ -> refresh() }
        orient.setOnCheckedChangeListener { _, _ -> refresh() }
        val sel = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) = refresh()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        quality.onItemSelectedListener = sel
        fps.onItemSelectedListener = sel
        bitrate.onItemSelectedListener = sel
        val tw = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        }
        url.addTextChangedListener(tw)
        key.addTextChangedListener(tw)
    }
}
