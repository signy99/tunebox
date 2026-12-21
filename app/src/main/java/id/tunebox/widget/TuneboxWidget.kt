package id.tunebox.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.widget.RemoteViews
import id.tunebox.MainActivity
import id.tunebox.R
import id.tunebox.data.InnerTube
import id.tunebox.data.LibraryStore
import id.tunebox.data.Track
import id.tunebox.player.PlayerController
import id.tunebox.player.RepeatMode
import okhttp3.Request
import kotlin.concurrent.thread

/** Widget layar utama Tunebox 1.1.2: 4x2 padat (progress+waktu,
 *  shuffle/repeat/favorit) + 4x1 ringkas berprogress. Latar gradasi
 *  warna cover, cover membulat, tombol jalan tanpa buka app. */
class TuneboxWidgetLarge : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager,
                          ids: IntArray) = WidgetUpdater.refresh(context)
}

class TuneboxWidgetSmall : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager,
                          ids: IntArray) = WidgetUpdater.refresh(context)
}

class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val controller = PlayerController.get(context)
        when (intent.action) {
            ACTION_TOGGLE -> controller.toggle()
            ACTION_NEXT -> controller.next()
            ACTION_PREV -> controller.previous()
            ACTION_SHUFFLE -> controller.toggleShuffle()
            ACTION_REPEAT -> controller.cycleRepeat()
            ACTION_FAV -> WidgetUpdater.toggleFavorite(context)
        }
    }
    companion object {
        const val ACTION_TOGGLE = "id.tunebox.widget.TOGGLE"
        const val ACTION_NEXT = "id.tunebox.widget.NEXT"
        const val ACTION_PREV = "id.tunebox.widget.PREV"
        const val ACTION_SHUFFLE = "id.tunebox.widget.SHUFFLE"
        const val ACTION_REPEAT = "id.tunebox.widget.REPEAT"
        const val ACTION_FAV = "id.tunebox.widget.FAV"
    }
}

object WidgetUpdater {
    private const val PREFS = "tunebox_widget"
    private const val GOLD = 0xFFE8B84B.toInt()
    private const val DIM = 0xFF8A94A0.toInt()
    private const val DARK = 0xFF1A1405.toInt()

    // Cache cover agar update progress berkala tidak fetch ulang.
    @Volatile private var cachedUrl: String? = null
    @Volatile private var cachedBmp: Bitmap? = null

    fun update(context: Context, track: Track?, isPlaying: Boolean,
               badge: String?, positionMs: Long = 0L, durationMs: Long = 0L,
               shuffle: Boolean = false, repeat: RepeatMode = RepeatMode.OFF,
               lyricLine: String = "") {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp.edit()
            .putString("track_id", track?.id ?: "")
            .putString("title", track?.title ?: "Tunebox")
            .putString("artist", track?.artist ?: "Ketuk untuk dengar")
            .putString("artwork", track?.artworkUrl)
            .putString("badge", badge ?: "")
            .putBoolean("playing", isPlaying)
            .putLong("position", positionMs)
            .putLong("duration",
                if (durationMs > 0) durationMs else track?.durationMs ?: 0L)
            .putBoolean("shuffle", shuffle)
            .putString("repeat", repeat.name)
            .putString("lyric", lyricLine)
            .apply()
        refresh(context)
    }

    /** Update ringan progress saja (dipanggil ticker ~5 dtk saat main). */
    fun updateProgress(context: Context, positionMs: Long, durationMs: Long,
                       lyricLine: String? = null) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = sp.edit().putLong("position", positionMs)
            .putLong("duration", durationMs)
        if (lyricLine != null) e.putString("lyric", lyricLine)
        e.apply()
        refresh(context)
    }

    /** Baris lirik berjalan saja (dipanggil saat baris berganti). */
    fun updateLyric(context: Context, lyricLine: String) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (sp.getString("lyric", "") == lyricLine) return
        sp.edit().putString("lyric", lyricLine).apply()
        refresh(context)
    }

    fun toggleFavorite(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = sp.getString("track_id", "") ?: ""
        if (id.isBlank()) return
        LibraryStore.init(context.applicationContext)
        LibraryStore.toggleFavorite(Track(
            id = id,
            title = sp.getString("title", "") ?: "",
            artist = sp.getString("artist", "") ?: "",
            artworkUrl = sp.getString("artwork", null),
            durationMs = sp.getLong("duration", 0L)))
        refresh(context)
    }

    fun refresh(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val title = sp.getString("title", "Tunebox") ?: "Tunebox"
        val artist = sp.getString("artist", "Ketuk untuk dengar") ?: ""
        val artwork = sp.getString("artwork", null)
        val badge = sp.getString("badge", "") ?: ""
        val playing = sp.getBoolean("playing", false)
        val position = sp.getLong("position", 0L)
        val duration = sp.getLong("duration", 0L)
        val shuffle = sp.getBoolean("shuffle", false)
        val repeat = runCatching {
            RepeatMode.valueOf(sp.getString("repeat", "OFF") ?: "OFF")
        }.getOrDefault(RepeatMode.OFF)
        val trackId = sp.getString("track_id", "") ?: ""
        val lyric = sp.getString("lyric", "") ?: ""
        LibraryStore.init(context.applicationContext)
        val isFav = trackId.isNotBlank() && LibraryStore.isFavorite(trackId)
        thread {
            val bmp = when {
                artwork == null -> null
                artwork == cachedUrl && cachedBmp != null -> cachedBmp
                else -> fetchBitmap(artwork)?.also {
                    cachedUrl = artwork; cachedBmp = it
                }
            }
            val manager = AppWidgetManager.getInstance(context)
            for ((cls, layout) in listOf(
                TuneboxWidgetLarge::class.java to R.layout.widget_tunebox_large,
                TuneboxWidgetSmall::class.java to R.layout.widget_tunebox_small,
            )) {
                val ids = manager.getAppWidgetIds(ComponentName(context, cls))
                if (ids.isEmpty()) continue
                val large = layout == R.layout.widget_tunebox_large
                val views = RemoteViews(context.packageName, layout)
                views.setTextViewText(R.id.widget_title, title)
                views.setTextViewText(R.id.widget_artist, artist)
                val frac = if (duration > 0)
                    (position * 1000 / duration).toInt().coerceIn(0, 1000) else 0
                views.setProgressBar(R.id.widget_progress, 1000, frac, false)
                if (large) {
                    views.setTextViewText(R.id.widget_badge,
                        badge.uppercase().ifBlank { "TUNEBOX" })
                    views.setTextViewText(R.id.widget_pos, fmt(position))
                    // Lirik jalan: tampil hanya bila ada baris aktif,
                    // tanpa lirik widget normal tanpa baris kosong.
                    views.setViewVisibility(R.id.widget_lyric,
                        if (lyric.isBlank()) android.view.View.GONE
                        else android.view.View.VISIBLE)
                    views.setTextViewText(R.id.widget_lyric, lyric)
                    views.setTextViewText(R.id.widget_remain,
                        "-" + fmt((duration - position).coerceAtLeast(0)))
                    views.setImageViewResource(R.id.widget_shuffle,
                        R.drawable.ic_widget_shuffle)
                    views.setInt(R.id.widget_shuffle, "setColorFilter",
                        if (shuffle) GOLD else DIM)
                    views.setImageViewResource(R.id.widget_repeat,
                        if (repeat == RepeatMode.ONE)
                            R.drawable.ic_widget_repeat_one
                        else R.drawable.ic_widget_repeat)
                    views.setInt(R.id.widget_repeat, "setColorFilter",
                        if (repeat == RepeatMode.OFF) DIM else GOLD)
                }
                views.setImageViewResource(R.id.widget_play,
                    if (playing) R.drawable.ic_widget_pause
                    else R.drawable.ic_widget_play)
                views.setInt(R.id.widget_play, "setColorFilter", DARK)
                views.setImageViewResource(R.id.widget_fav,
                    if (isFav) R.drawable.ic_widget_heart
                    else R.drawable.ic_widget_heart_border)
                views.setInt(R.id.widget_fav, "setColorFilter",
                    if (isFav) GOLD else Color.WHITE)
                bmp?.let {
                    views.setImageViewBitmap(R.id.widget_cover,
                        rounded(it, if (large) 36f else 24f))
                    views.setImageViewBitmap(R.id.widget_bg_image,
                        gradientBg(it))
                }
                val open = PendingIntent.getActivity(context, 2001,
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(MainActivity.EXTRA_OPEN_PLAYER, true)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE)
                views.setOnClickPendingIntent(R.id.widget_cover, open)
                views.setOnClickPendingIntent(R.id.widget_title, open)
                views.setOnClickPendingIntent(R.id.widget_play,
                    actionIntent(context, WidgetActionReceiver.ACTION_TOGGLE, 2002))
                views.setOnClickPendingIntent(R.id.widget_next,
                    actionIntent(context, WidgetActionReceiver.ACTION_NEXT, 2003))
                views.setOnClickPendingIntent(R.id.widget_prev,
                    actionIntent(context, WidgetActionReceiver.ACTION_PREV, 2004))
                views.setOnClickPendingIntent(R.id.widget_fav,
                    actionIntent(context, WidgetActionReceiver.ACTION_FAV, 2005))
                if (large) {
                    views.setOnClickPendingIntent(R.id.widget_shuffle,
                        actionIntent(context,
                            WidgetActionReceiver.ACTION_SHUFFLE, 2006))
                    views.setOnClickPendingIntent(R.id.widget_repeat,
                        actionIntent(context,
                            WidgetActionReceiver.ACTION_REPEAT, 2007))
                }
                ids.forEach { manager.updateAppWidget(it, views) }
            }
        }
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun actionIntent(context: Context, action: String,
                             requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(context, requestCode,
            Intent(context, WidgetActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun fetchBitmap(url: String): Bitmap? = runCatching {
        val req = Request.Builder().url(url).build()
        InnerTube.httpClient.newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: return null
            val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return null
            Bitmap.createScaledBitmap(full, 288, 288, true)
        }
    }.getOrNull()

    private fun rounded(src: Bitmap, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height,
            Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawRoundRect(RectF(0f, 0f, src.width.toFloat(),
            src.height.toFloat()), radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    /** Latar gradasi diagonal: warna dominan cover digelapkan ke hitam,
     *  sudut membulat mengikuti bentuk widget. */
    private fun gradientBg(src: Bitmap): Bitmap {
        val w = 640; val h = 320
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val dom = darkDominant(src, 0.55f, 90)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                dom, Color.rgb(12, 13, 17), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()),
            56f, 56f, paint)
        return out
    }

    private fun darkDominant(bmp: Bitmap, factor: Float, cap: Int): Int {
        val small = Bitmap.createScaledBitmap(bmp, 8, 8, true)
        var r = 0L; var g = 0L; var b = 0L
        for (x in 0 until 8) for (y in 0 until 8) {
            val c = small.getPixel(x, y)
            r += Color.red(c); g += Color.green(c); b += Color.blue(c)
        }
        val n = 64L
        return Color.rgb(
            (r / n * factor).toInt().coerceIn(14, cap),
            (g / n * factor).toInt().coerceIn(14, cap),
            (b / n * factor).toInt().coerceIn(16, cap + 10))
    }
}
