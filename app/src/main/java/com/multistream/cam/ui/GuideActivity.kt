package com.multistream.cam.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.multistream.cam.R

/** In-app guide: how the app works and how to get stream keys. */
class GuideActivity : AppCompatActivity() {

    private val d get() = resources.displayMetrics.density
    private lateinit var body: LinearLayout
    private val sections = HashMap<String, View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(0x12, 0x12, 0x17)) }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * d).toInt()
            setPadding(p, p, p, p)
        }
        // keep text at a readable width on wide landscape screens
        val wrap = LinearLayout(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        wrap.addView(body, LinearLayout.LayoutParams((640 * d).toInt().coerceAtMost(resources.displayMetrics.widthPixels), -2))
        scroll.addView(wrap)
        setContentView(scroll)

        header()

        section("start", "איך משתמשים – בקצרה", R.mipmap.ic_launcher_round)
        step(1, "בצד המסך יש כרטיס לכל יעד: שמירה בטלפון, פייסבוק, יוטיוב ושרת נוסף.")
        step(2, "לוחצים על העיגול בצד הכרטיס כדי לסמן ✓ – כל מה שמסומן ישודר יחד.")
        step(3, "לחיצה על הכרטיס עצמו פותחת את ההגדרות שלו: לרוחב / לאורך, איכות, פריימים, ומפתח שידור.")
        step(4, "לוחצים על הכפתור האדום הגדול \"שדר\" – כל היעדים המסומנים מתחילים יחד. לחיצה נוספת עוצרת הכל.")
        step(5, "אפשר גם להתחיל או לעצור רק יעד אחד – מתוך החלון של אותו יעד, גם באמצע שידור.")

        section("vertical", "שידור לאורך + מעקב", R.drawable.ic_track)
        para("יעד שמוגדר \"לאורך 9:16\" מקבל רק חלק מהתמונה הרחבה – המסגרת הלבנה על המסך מראה בדיוק איזה חלק.")
        bullet("גוררים את המסגרת באצבע כדי להזיז אותה.")
        bullet("\"מעקב\" – המסגרות זזות לבד אחרי הפנים של מי שמצולם.")
        bullet("\"מרכז\" – מחזיר את המסגרת לאמצע.")
        bullet("בתחתית המסך יש חלון קטן לכל יעד שמראה בדיוק מה הוא מקבל. כפתור 👁 מסתיר / מציג.")

        section("zoom", "זום – לכל יעד בנפרד או לכולם", R.drawable.ic_recenter)
        bullet("🎯 הכל (ברירת מחדל): צביטה בשתי אצבעות או כפתורי 1x / 2x / 4x למעלה = זום של המצלמה על כל היעדים יחד.")
        bullet("זום רק ליעד אחד: לוחצים על התצוגה הקטנה שלו למטה (או על המסגרת שלו) – היא נצבעת בזהב, ומעכשיו הזום והגרירה משפיעים רק עליו.")
        bullet("דוגמה: פייסבוק בזום 2x על הפנים, וההקלטה בטלפון נשארת רחבה – כל אחד עם מה שבחרת לו.")
        bullet("כדי לחזור לזום על הכל – לוחצים \"🎯 ... ✕\" למעלה, או שוב על אותה תצוגה.")
        bullet("לחיצה ארוכה על תצוגה קטנה מגדילה אותה.")
        bullet("\"מרכז\" מחזיר את המסגרת של היעד שנבחר (או של כולם) לאמצע ובלי זום.")

        section("facebook", "פייסבוק – איך משיגים מפתח שידור", R.drawable.ic_dest_facebook)
        step(1, "לוחצים על הכפתור הכחול \"🔑 להעתקת המפתח לחץ כאן\" (למטה, או בחלון של פייסבוק באפליקציה) – נפתח Facebook Live Producer.")
        step(2, "בוחרים \"שידור חי\" ואיפה לפרסם – הפרופיל שלך או דף שאתה מנהל.")
        step(3, "בוחרים \"תוכנת שידור\" (Streaming software).")
        step(4, "מעתיקים את \"מפתח השידור\" (Stream key).")
        step(5, "חוזרים לאפליקציה, לוחצים על כרטיס \"פייסבוק לייב\" ואז על \"📋 הדבק\". את \"כתובת השרת\" לא משנים.")
        step(6, "מתחילים לשדר באפליקציה, ואז חוזרים לדף של פייסבוק ולוחצים \"שידור חי\" (Go live) – רק אז הצופים רואים.")
        tip("כדאי לסמן בפייסבוק \"השתמש במפתח שידור קבוע\" (persistent stream key) – ככה לא צריך להעתיק מפתח חדש בכל פעם.")
        tip("לשידור ניסיון: בחר בפייסבוק פרטיות \"רק אני\".")
        tip("פייסבוק תומך עד 1080p. לשידור לאורך בחר \"לאורך 9:16\".")
        link("🔑 להעתקת המפתח לחץ כאן – פייסבוק", FACEBOOK_URL, Color.rgb(0x18, 0x77, 0xF2))

        section("youtube", "יוטיוב – איך משיגים מפתח שידור", R.drawable.ic_dest_youtube)
        step(1, "לוחצים על הכפתור האדום \"🔑 להעתקת המפתח לחץ כאן\" (למטה, או בחלון של יוטיוב באפליקציה) – נפתח YouTube Studio.")
        step(2, "לוחצים \"יצירה\" ← \"שידור חי\" (Go live).")
        step(3, "בפעם הראשונה יוטיוב צריך לאשר את הערוץ לשידורים חיים – זה יכול לקחת עד 24 שעות.")
        step(4, "בלשונית \"שידור\" (Stream) מעתיקים את \"מפתח השידור\" (Stream key).")
        step(5, "חוזרים לאפליקציה, לוחצים על כרטיס \"יוטיוב לייב\" ואז על \"📋 הדבק\". את \"כתובת השרת\" לא משנים.")
        tip("ביוטיוב המפתח קבוע – מעתיקים פעם אחת וזהו.")
        tip("אם מפעילים ביוטיוב \"התחלה אוטומטית\" (Auto-start), השידור עולה לאוויר לבד ברגע שמתחילים לשדר מהאפליקציה. אחרת לוחצים \"שידור חי\" ב-YouTube Studio.")
        tip("יוטיוב תומך עד 4K.")
        link("🔑 להעתקת המפתח לחץ כאן – יוטיוב", YOUTUBE_URL, Color.rgb(0xFF, 0x00, 0x33))

        section("record", "שמירה בטלפון", R.drawable.ic_dest_record)
        para("הסרטון נשמר בגלריה, בתיקייה Movies/MultiStreamCam. אפשר לבחור לרוחב או לאורך ובאיזו איכות – עד 4K. ההקלטה נשמרת באיכות מלאה גם כשהאינטרנט חלש.")

        section("custom", "שרת RTMP נוסף", R.drawable.ic_dest_custom)
        para("לפלטפורמות אחרות (למשל Twitch). מדביקים את כתובת השרת ואת מפתח השידור שהפלטפורמה נותנת. אם לא צריך – משאירים כבוי.")

        section("tips", "טיפים חשובים", R.drawable.ic_eye)
        bullet("🔒 מפתח שידור הוא כמו סיסמה – אל תשלח אותו לאף אחד.")
        bullet("📶 צריך אינטרנט טוב בהעלאה: בערך 5–10 מגה לכל שידור. Wi-Fi או 5G מומלצים.")
        bullet("🔋 שידור ארוך מחמם ומרוקן סוללה – מומלץ לחבר מטען.")
        bullet("⚠️ אם יעד מראה שגיאה – נסה להוריד לו איכות (למשל מ-4K ל-1080p).")
        bullet("📉 כשהאינטרנט נחלש האפליקציה מורידה איכות לבד וממשיכה, ואם החיבור נופל – מתחברת מחדש לבד.")
        bullet("📱 השידור ממשיך גם כשהמסך כבוי.")

        val done = MaterialButton(this).apply {
            text = "הבנתי, בוא נתחיל"
            textSize = 16f
            cornerRadius = (16 * d).toInt()
            setOnClickListener { finish() }
        }
        body.addView(done, LinearLayout.LayoutParams(-1, (56 * d).toInt()).apply { topMargin = (24 * d).toInt() })

        intent.getStringExtra(EXTRA_SECTION)?.let { key ->
            scroll.post { sections[key]?.let { scroll.smoothScrollTo(0, it.top) } }
        }
    }

    // ------------------------------------------------------------------ building blocks

    private fun header() {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher_round) },
            LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((12 * d).toInt(), 0, 0, 0) }
        col.addView(text(getString(R.string.app_name), 24f, Color.rgb(0xFF, 0xD5, 0x4F), true))
        col.addView(text("מצלמה אחת – שידור לכמה פלטפורמות בבת אחת", 14f, Color.argb(200, 255, 255, 255), false))
        row.addView(col)
        body.addView(row)
    }

    private fun section(key: String, title: String, icon: Int) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (28 * d).toInt(), 0, (8 * d).toInt())
        }
        row.addView(ImageView(this).apply { setImageResource(icon) },
            LinearLayout.LayoutParams((30 * d).toInt(), (30 * d).toInt()))
        row.addView(text(title, 19f, Color.WHITE, true).apply { setPadding((10 * d).toInt(), 0, 0, 0) })
        body.addView(row)
        sections[key] = row
    }

    private fun step(n: Int, s: String) {
        val row = LinearLayout(this).apply { setPadding(0, (5 * d).toInt(), 0, (5 * d).toInt()) }
        val num = text("$n", 13f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(0xFF, 0x2D, 0x55)) }
        }
        row.addView(num, LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()))
        row.addView(text(s, 15f, Color.argb(230, 255, 255, 255), false).apply {
            setPadding((10 * d).toInt(), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(row)
    }

    private fun bullet(s: String) {
        body.addView(text("•  $s", 15f, Color.argb(230, 255, 255, 255), false).apply {
            setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
        })
    }

    private fun para(s: String) {
        body.addView(text(s, 15f, Color.argb(230, 255, 255, 255), false))
    }

    private fun tip(s: String) {
        body.addView(text("💡 $s", 14f, Color.rgb(0xFF, 0xD5, 0x4F), false).apply {
            val p = (10 * d).toInt()
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(Color.argb(30, 255, 213, 79))
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })
    }

    private fun link(label: String, url: String, color: Int) {
        val b = MaterialButton(this).apply {
            text = "$label  ↗"
            cornerRadius = (14 * d).toInt()
            backgroundTintList = android.content.res.ColorStateList.valueOf(color)
            setOnClickListener { openUrl(this@GuideActivity, url) }
        }
        body.addView(b, LinearLayout.LayoutParams(-1, (52 * d).toInt()).apply { topMargin = (12 * d).toInt() })
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setLineSpacing(3 * d, 1f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    companion object {
        const val EXTRA_SECTION = "section"
        const val FACEBOOK_URL = "https://www.facebook.com/live/producer"
        const val YOUTUBE_URL = "https://www.youtube.com/live_dashboard"
        private const val PREFS = "guide"

        fun open(ctx: Context, section: String? = null) {
            ctx.startActivity(Intent(ctx, GuideActivity::class.java).putExtra(EXTRA_SECTION, section))
        }

        /** Opens the guide once, the first time the app runs. */
        fun showOnFirstRun(ctx: Context) {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.getBoolean("seen", false)) {
                p.edit().putBoolean("seen", true).apply()
                open(ctx)
            }
        }

        fun openUrl(ctx: Context, url: String) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(ctx, url, Toast.LENGTH_LONG).show()
            }
        }
    }
}
