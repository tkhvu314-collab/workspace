package com.multistream.cam.engine

import android.content.Context

enum class DestType(val key: String, val label: String, val isRtmp: Boolean, val defaultUrl: String) {
    RECORD("record", "שמירה בטלפון", false, ""),
    FACEBOOK("facebook", "פייסבוק לייב", true, "rtmps://live-api-s.facebook.com:443/rtmp/"),
    YOUTUBE("youtube", "יוטיוב לייב", true, "rtmp://a.rtmp.youtube.com/live2"),
    CUSTOM("custom", "שרת RTMP נוסף", true, ""),
}

/** Short side of the output in pixels. Landscape 1080 = 1920x1080, portrait 1080 = 1080x1920. */
val QUALITIES = intArrayOf(2160, 1440, 1080, 720, 480)
val FPS_OPTIONS = intArrayOf(24, 25, 30, 50, 60)
/** 0 = automatic. Values in Mbps. */
val BITRATE_OPTIONS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 80)

fun qualityLabel(q: Int): String = when (q) {
    2160 -> "4K (2160p)"
    1440 -> "2K (1440p)"
    1080 -> "Full HD (1080p)"
    720 -> "HD (720p)"
    else -> "${q}p"
}

data class DestConfig(
    val type: DestType,
    val enabled: Boolean,
    val portrait: Boolean,
    val quality: Int,
    val fps: Int,
    val bitrateMbps: Int,
    val url: String,
    val key: String,
) {
    /** Output width/height (even numbers, 16:9 or 9:16). */
    val width: Int get() = if (portrait) quality else longSide()
    val height: Int get() = if (portrait) longSide() else quality

    private fun longSide(): Int {
        val l = quality * 16 / 9
        return l + (l and 1)
    }

    /** Bits per second actually used by the encoder. */
    val bitrate: Int
        get() {
            if (bitrateMbps > 0) return bitrateMbps * 1_000_000
            val base = when {
                quality >= 2160 -> 35.0
                quality >= 1440 -> 16.0
                quality >= 1080 -> 8.0
                quality >= 720 -> 4.0
                else -> 1.5
            }
            val fpsFactor = if (fps > 30) 1.5 else 1.0
            val recordFactor = if (type == DestType.RECORD) 1.6 else 1.0
            return (base * fpsFactor * recordFactor * 1_000_000).toInt()
        }

    val fullUrl: String
        get() {
            val u = url.trim()
            val k = key.trim()
            if (k.isEmpty()) return u
            return if (u.endsWith("/")) u + k else "$u/$k"
        }

    fun summary(): String {
        val o = if (portrait) "לאורך" else "לרוחב"
        return "$o • ${width}x$height • ${fps}fps • ${"%.1f".format(bitrate / 1e6)}Mbps"
    }
}

object Settings {
    private const val PREFS = "dest_settings"

    fun load(ctx: Context, t: DestType): DestConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val k = t.key
        return DestConfig(
            type = t,
            enabled = p.getBoolean("${k}_enabled", t == DestType.RECORD || t == DestType.FACEBOOK),
            portrait = p.getBoolean("${k}_portrait", t == DestType.FACEBOOK),
            quality = p.getInt("${k}_quality", if (t == DestType.RECORD) 2160 else 1080),
            fps = p.getInt("${k}_fps", 30),
            bitrateMbps = p.getInt("${k}_bitrate", 0),
            url = p.getString("${k}_url", t.defaultUrl) ?: t.defaultUrl,
            key = p.getString("${k}_key", "") ?: "",
        )
    }

    fun loadAll(ctx: Context): List<DestConfig> = DestType.entries.map { load(ctx, it) }

    fun save(ctx: Context, c: DestConfig) {
        val k = c.type.key
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("${k}_enabled", c.enabled)
            .putBoolean("${k}_portrait", c.portrait)
            .putInt("${k}_quality", c.quality)
            .putInt("${k}_fps", c.fps)
            .putInt("${k}_bitrate", c.bitrateMbps)
            .putString("${k}_url", c.url)
            .putString("${k}_key", c.key)
            .apply()
    }
}
