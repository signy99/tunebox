package id.tunebox.data

import android.content.Context
import android.content.SharedPreferences

/** Preferensi user, tersimpan di SharedPreferences dan diterapkan ke player. */
object Prefs {
    private var sp: SharedPreferences? = null

    fun init(context: Context) {
        if (sp == null) sp = context.getSharedPreferences("tunebox", Context.MODE_PRIVATE)
    }

    var pureMode: Boolean
        get() = sp?.getBoolean("pure_mode", true) ?: true
        set(v) { sp?.edit()?.putBoolean("pure_mode", v)?.apply() }

    /** false = Opus tertinggi dulu (default), true = AAC tertinggi dulu. */
    var preferAac: Boolean
        get() = sp?.getBoolean("prefer_aac", false) ?: false
        set(v) { sp?.edit()?.putBoolean("prefer_aac", v)?.apply() }

    /** Crossfade antar lagu dalam detik (0 = mati). */
    var crossfadeSec: Int
        get() = sp?.getInt("crossfade_sec", 0) ?: 0
        set(v) { sp?.edit()?.putInt("crossfade_sec", v)?.apply() }

    /** Tema UI: elegan | glass | minimal (default Premium Dark Elegan). */
    var themeId: String
        get() = sp?.getString("theme_id", "elegan") ?: "elegan"
        set(v) { sp?.edit()?.putString("theme_id", v)?.apply() }

    /** Pencarian terakhir (maks 8), dipisah baris baru. */
    var recentSearches: List<String>
        get() = sp?.getString("recent_searches", null)
            ?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
        set(v) { sp?.edit()?.putString("recent_searches",
            v.take(8).joinToString("\n"))?.apply() }

    /** Kirim laporan crash otomatis (Sentry), default ON, data teknis saja. */
    var crashReportOptIn: Boolean
        get() = sp?.getBoolean("crash_report_opt_in", true) ?: true
        set(v) { sp?.edit()?.putBoolean("crash_report_opt_in", v)?.apply() }

    /** Posisi terakhir lagu terakhir (hero "Lanjut dengarkan" 1.0.4). */
    var lastTrackId: String?
        get() = sp?.getString("last_track_id", null)
        set(v) { sp?.edit()?.putString("last_track_id", v)?.apply() }
    var lastPositionMs: Long
        get() = sp?.getLong("last_position_ms", 0L) ?: 0L
        set(v) { sp?.edit()?.putLong("last_position_ms", v)?.apply() }

    /** Panduan izin baterai sudah pernah ditampilkan di awal. */
    var batteryGuideShown: Boolean
        get() = sp?.getBoolean("battery_guide_shown", false) ?: false
        set(v) { sp?.edit()?.putBoolean("battery_guide_shown", v)?.apply() }

    /** Autoplay/radio: antrean habis -> lanjut lagu relevan. Default nyala. */
    var autoplay: Boolean
        get() = sp?.getBoolean("autoplay", true) ?: true
        set(v) { sp?.edit()?.putBoolean("autoplay", v)?.apply() }

    /** Hemat data: saat seluler pilih Opus bitrate rendah. Default mati. */
    var dataSaver: Boolean
        get() = sp?.getBoolean("data_saver", false) ?: false
        set(v) { sp?.edit()?.putBoolean("data_saver", v)?.apply() }

    var showBadge: Boolean
        get() = sp?.getBoolean("show_badge", true) ?: true
        set(v) { sp?.edit()?.putBoolean("show_badge", v)?.apply() }
}
