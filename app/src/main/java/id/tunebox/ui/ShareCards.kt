package id.tunebox.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as GColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.tunebox.data.Lyrics
import id.tunebox.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Kartu share lagu 9:16 (1080x1920) — 5 gaya pilihan pengguna,
 * meniru desain contoh boss 21 Des 2026 (share-card-1..5.png),
 * BUKAN gaya polos Spotify: cover asli lagu, badge format nyata,
 * potongan lirik aktif. Dirender Canvas Android, dibagikan via
 * ACTION_SEND (WA / IG Story / Threads / dll dari share sheet).
 */
enum class ShareCardStyle(val label: String) {
    COVER_LIRIK("Cover + lirik"),
    VINYL("Vinyl"),
    KASET("Kaset retro"),
    TIKET("Tiket gig"),
    EDITORIAL("Editorial"),
}

private data class ShareCardData(
    val track: Track,
    val badge: String?,
    val positionMs: Long,
    val durationMs: Long,
    val lyricActive: String?,
    val lyricNext: String?,
    val cover: Bitmap?,
)

private const val CW = 1080f
private const val CH = 1920f
private val GOLD = GColor.rgb(245, 166, 35)
private val GOLD_SOFT = GColor.rgb(255, 205, 90)
private val CREAM = GColor.rgb(250, 244, 228)
private val INK = GColor.rgb(28, 24, 30)

private fun bold() = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
private fun normal() = Typeface.DEFAULT
private fun serifBoldItalic() =
    Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)

private class CardCanvas(val canvas: Canvas, val d: ShareCardData) {
    fun paint(color: Int, style: Paint.Style = Paint.Style.FILL) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; this.style = style }

    fun rect(l: Float, t: Float, r: Float, b: Float, color: Int) =
        canvas.drawRect(l, t, r, b, paint(color))

    fun roundRect(l: Float, t: Float, r: Float, b: Float, rad: Float, color: Int) =
        canvas.drawRoundRect(RectF(l, t, r, b), rad, rad, paint(color))

    fun circle(cx: Float, cy: Float, r: Float, color: Int) =
        canvas.drawCircle(cx, cy, r, paint(color))

    fun ring(cx: Float, cy: Float, r: Float, color: Int, width: Float) =
        canvas.drawCircle(cx, cy, r, paint(color, Paint.Style.STROKE)
            .apply { strokeWidth = width })

    fun vGradient(l: Float, t: Float, r: Float, b: Float, colors: IntArray,
                  stops: FloatArray? = null) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(l, t, l, b, colors, stops, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(l, t, r, b, p)
    }

    /** Teks satu baris, baseline di [y], terpotong ellipsis selebar [maxW]. */
    fun text(s: String, x: Float, y: Float, size: Float, color: Int,
             tf: Typeface = normal(), align: Paint.Align = Paint.Align.LEFT,
             maxW: Float = CW - 128f, letterSpacing: Float = 0f) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = tf
            textAlign = align; this.letterSpacing = letterSpacing
        }
        val shown = TextUtils.ellipsize(s, TextPaint(p), maxW,
            TextUtils.TruncateAt.END).toString()
        canvas.drawText(shown, x, y, p)
    }

    /** Teks membungkus; [y] = atas blok. Mengembalikan tinggi blok. */
    fun wrapped(s: String, x: Float, y: Float, width: Float, size: Float,
                color: Int, tf: Typeface = bold(), maxLines: Int = 2,
                align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
                lineSpacing: Float = 1.05f): Float {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = tf
        }
        val layout = StaticLayout.Builder
            .obtain(s, 0, s.length, p, width.toInt())
            .setAlignment(align).setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(0f, lineSpacing).build()
        canvas.save(); canvas.translate(x, y); layout.draw(canvas); canvas.restore()
        return layout.height.toFloat()
    }

    /** Cover asli lagu, crop tengah, memenuhi [dst] (opsional membulat/lingkaran). */
    fun cover(dst: RectF, radius: Float = 0f, circle: Boolean = false,
              fallback: Int = GColor.rgb(42, 54, 112)) {
        val clip = Path()
        if (circle) clip.addCircle(dst.centerX(), dst.centerY(),
            min(dst.width(), dst.height()) / 2f, Path.Direction.CW)
        else if (radius > 0f) clip.addRoundRect(dst, radius, radius, Path.Direction.CW)
        else clip.addRect(dst, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        val bmp = d.cover
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val scale = maxOf(dst.width() / bmp.width, dst.height() / bmp.height)
            val sw = dst.width() / scale; val sh = dst.height() / scale
            val src = Rect(((bmp.width - sw) / 2).toInt(), ((bmp.height - sh) / 2).toInt(),
                ((bmp.width + sw) / 2).toInt(), ((bmp.height + sh) / 2).toInt())
            canvas.drawBitmap(bmp, src, dst,
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            rect(dst.left, dst.top, dst.right, dst.bottom, fallback)
            text("♪", dst.centerX(), dst.centerY() + dst.height() * 0.16f,
                dst.height() * 0.45f, GColor.argb(200, 255, 255, 255),
                normal(), Paint.Align.CENTER, dst.width())
        }
        canvas.restore()
    }

    fun logo(x: Float, y: Float, textColor: Int) {
        // Kecil elegan (versi aesthetic final 21 Des 2026).
        roundRect(x, y, x + 39f, y + 39f, 11f, GOLD)
        val cx = x + 19.5f; val cy = y + 19.5f
        listOf(10f, 19f, 14f).forEachIndexed { i, hh ->
            val bx = cx - 11f + i * 11f
            roundRect(bx - 2.5f, cy - hh / 2, bx + 2.5f, cy + hh / 2, 2.5f,
                GColor.rgb(20, 16, 8))
        }
        text("Tunebox", x + 50f, y + 31f, 31f, textColor, bold())
    }

    /** Badge format nyata di kanan atas; tidak digambar bila format tak diketahui. */
    fun badgeTopRight(y: Float, dark: Boolean) {
        val label = d.badge?.uppercase()?.takeIf { it.isNotBlank() } ?: return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 27f; typeface = bold() }
        val bw = p.measureText(label) + 72f
        val x = CW - 64f - bw
        roundRect(x, y, x + bw, y + 52f, 26f,
            if (dark) GColor.rgb(18, 18, 20) else GColor.WHITE)
        circle(x + 29f, y + 26f, 7f, GOLD)
        text(label, x + 48f, y + 37f, 27f,
            if (dark) GOLD_SOFT else GColor.rgb(18, 18, 20), bold(),
            maxW = bw - 60f)
    }

    fun progress(x: Float, y: Float, w: Float, fg: Int, bg: Int) {
        val dur = if (d.durationMs > 0) d.durationMs else d.track.durationMs
        val frac = if (dur > 0) (d.positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f
        roundRect(x, y, x + w, y + 12f, 6f, bg)
        if (frac > 0f) roundRect(x, y, x + w * frac, y + 12f, 6f, fg)
        circle(x + w * frac, y + 6f, 12f, GColor.WHITE)
    }

    fun footer(y: Float, color: Int) =
        text("DENGARKAN DI TUNEBOX", CW / 2, y, 26f, color, bold(),
            Paint.Align.CENTER, letterSpacing = 0.22f)

    fun lyricBlock(x: Float, y: Float, width: Float, activeColor: Int,
                   nextColor: Int, size: Float = 48f,
                   align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): Float {
        var cy = y
        d.lyricActive?.let {
            cy += wrapped("“$it”", x, cy, width, size, activeColor, bold(), 2, align)
        }
        d.lyricNext?.let {
            cy += 8f + wrapped(it, x, cy, width, size - 6f, nextColor,
                normal(), 1, align)
        }
        return cy - y
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** 1 — Cover penuh + lirik emas. */
private fun cardCover(c: CardCanvas) {
    val d = c.d
    c.cover(RectF(0f, 0f, CW, CH))
    c.vGradient(0f, 0f, CW, CH,
        intArrayOf(GColor.argb(90, 0, 0, 0), GColor.TRANSPARENT,
            GColor.argb(120, 5, 6, 18), GColor.argb(242, 5, 6, 18)),
        floatArrayOf(0f, 0.30f, 0.62f, 1f))
    c.logo(64f, 64f, GColor.WHITE); c.badgeTopRight(62f, dark = false)
    c.text("SEDANG DIPUTAR", 64f, 1085f, 30f, GColor.rgb(255, 205, 110),
        bold(), letterSpacing = 0.18f)
    var y = 1110f + c.wrapped(d.track.title, 60f, 1110f, CW - 124f, 112f,
        GColor.WHITE, bold(), maxLines = 2, lineSpacing = 1.0f)
    y += 18f
    c.text(d.track.artist, 64f, y + 50f, 52f, GColor.rgb(235, 235, 240))
    y += 92f
    if (d.lyricActive != null) {
        c.roundRect(64f, y, 72f, y + 150f, 4f, GOLD)
        c.lyricBlock(105f, y, CW - 170f, GOLD_SOFT, GColor.rgb(220, 220, 228))
    }
    c.progress(64f, 1705f, CW - 128f, GOLD, GColor.argb(70, 255, 255, 255))
    val dur = if (d.durationMs > 0) d.durationMs else d.track.durationMs
    c.text(fmt(d.positionMs), 64f, 1772f, 30f, GColor.rgb(210, 210, 218))
    if (dur > 0) c.text(fmt(dur), CW - 64f, 1772f, 30f,
        GColor.rgb(210, 210, 218), normal(), Paint.Align.RIGHT)
    c.footer(1865f, GColor.WHITE)
}

/** 2 — Vinyl berputar, cover jadi label tengah. */
private fun cardVinyl(c: CardCanvas) {
    val d = c.d
    c.vGradient(0f, 0f, CW, CH,
        intArrayOf(GColor.rgb(24, 22, 30), GColor.rgb(8, 8, 12)))
    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(325f, 755f, 620f,
            GColor.argb(70, 245, 140, 50), GColor.TRANSPARENT,
            Shader.TileMode.CLAMP)
    }
    c.canvas.drawRect(0f, 0f, CW, CH, glow)
    c.logo(64f, 64f, GColor.WHITE); c.badgeTopRight(62f, dark = false)
    val cx = 540f; val cy = 760f; val r = 455f
    c.circle(cx, cy + 14f, r + 18f, GColor.argb(120, 0, 0, 0))
    c.circle(cx, cy, r, GColor.rgb(12, 12, 14))
    c.ring(cx, cy, r - 2f, GColor.rgb(70, 70, 78), 3f)
    var rr = r - 28f
    while (rr > 200f) {
        c.ring(cx, cy, rr, GColor.argb(180, 42, 42, 48), 2f); rr -= 26f
    }
    val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 22f
        color = GColor.argb(95, 255, 255, 255); strokeCap = Paint.Cap.ROUND
    }
    c.canvas.drawArc(RectF(cx - r + 55, cy - r + 55, cx + r - 55, cy + r - 55),
        205f, 80f, false, arcPaint)
    arcPaint.color = GColor.argb(70, 255, 190, 90); arcPaint.strokeWidth = 14f
    c.canvas.drawArc(RectF(cx - r + 110, cy - r + 110, cx + r - 110, cy + r - 110),
        20f, 55f, false, arcPaint)
    c.cover(RectF(cx - 190, cy - 190, cx + 190, cy + 190), circle = true)
    c.ring(cx, cy, 190f, GColor.rgb(255, 205, 110), 5f)
    c.circle(cx, cy, 24f, GColor.rgb(238, 232, 220))
    c.ring(cx, cy, 24f, GColor.rgb(30, 30, 30), 4f)
    // Tonearm
    val arm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GColor.rgb(220, 220, 226); strokeWidth = 20f
        strokeCap = Paint.Cap.ROUND
    }
    c.canvas.drawLine(930f, 350f, 705f, 610f, arm)
    arm.color = GColor.rgb(130, 130, 140); arm.strokeWidth = 5f
    c.canvas.drawLine(930f, 350f, 705f, 610f, arm)
    c.circle(930f, 350f, 50f, GColor.rgb(210, 210, 216))
    c.ring(930f, 350f, 50f, GColor.rgb(90, 90, 98), 4f)
    c.roundRect(660f, 585f, 735f, 650f, 14f, GOLD)
    c.text("NOW SPINNING", CW / 2, 1355f, 30f, GColor.rgb(255, 205, 110),
        bold(), Paint.Align.CENTER, letterSpacing = 0.2f)
    var y = 1385f + c.wrapped(d.track.title, 84f, 1385f, CW - 168f, 80f,
        GColor.WHITE, bold(), maxLines = 2,
        align = Layout.Alignment.ALIGN_CENTER)
    c.text(d.track.artist, CW / 2, y + 58f, 50f, GColor.rgb(220, 220, 228),
        normal(), Paint.Align.CENTER)
    y += 92f
    if (d.lyricActive != null)
        c.wrapped("“${d.lyricActive}”", 104f, y, CW - 208f, 38f, GOLD_SOFT,
            normal(), maxLines = 2, align = Layout.Alignment.ALIGN_CENTER)
    val rnd = kotlin.random.Random(d.track.id.hashCode())
    for (i in 0 until 28) {
        val x = 190f + i * 25f; val hh = rnd.nextInt(18, 75).toFloat()
        c.roundRect(x, 1780f - hh, x + 12f, 1780f, 6f,
            if (i % 4 != 0) GOLD else GColor.WHITE)
    }
    c.footer(1860f, GColor.WHITE)
}

/** 3 — Kaset retro. */
private fun cardKaset(c: CardCanvas) {
    val d = c.d
    c.vGradient(0f, 0f, CW, CH,
        intArrayOf(GColor.rgb(244, 226, 190), GColor.rgb(232, 196, 150)))
    val stripes = listOf(GColor.rgb(214, 92, 52), GOLD,
        GColor.rgb(62, 122, 116), GColor.rgb(42, 54, 112))
    stripes.forEachIndexed { i, col ->
        c.rect(0f, 150f + i * 26f, CW, 176f + i * 26f, col)
    }
    c.logo(64f, 58f, GColor.rgb(42, 34, 24)); c.badgeTopRight(56f, dark = true)
    c.text("MIXTAPE BUAT KAMU", 64f, 332f, 32f, GColor.rgb(150, 70, 40),
        bold(), letterSpacing = 0.12f)
    var y = 355f + c.wrapped(d.track.title, 60f, 355f, CW - 124f, 100f,
        GColor.rgb(42, 34, 24), bold(), maxLines = 2, lineSpacing = 1.0f)
    c.text("${d.track.artist}  •  Side A", 64f, y + 58f, 46f,
        GColor.rgb(92, 68, 48))
    val x0 = 74f; val y0 = 730f; val x1 = CW - 74f; val y1 = 1320f
    c.roundRect(x0 + 14, y0 + 20, x1 + 14, y1 + 20, 46f,
        GColor.argb(90, 120, 82, 50))
    c.roundRect(x0, y0, x1, y1, 46f, GColor.rgb(38, 38, 44))
    // Label kaset: cover asli memudar di belakang teks label.
    c.cover(RectF(x0 + 46, y0 + 46, x1 - 46, y0 + 330), radius = 30f,
        fallback = GColor.rgb(250, 242, 222))
    c.roundRect(x0 + 46, y0 + 46, x1 - 46, y0 + 330, 30f,
        GColor.argb(205, 250, 242, 222))
    stripes.take(3).forEachIndexed { i, col ->
        c.rect(x0 + 46, y0 + 250 + i * 24, x1 - 46, y0 + 274 + i * 24, col)
    }
    c.text(d.track.title, CW / 2, y0 + 140f, 58f, GColor.rgb(42, 34, 24),
        serifBoldItalic(), Paint.Align.CENTER, maxW = x1 - x0 - 140f)
    c.text("— ${d.track.artist} —", CW / 2, y0 + 212f, 42f,
        GColor.rgb(150, 70, 40), serifBoldItalic(), Paint.Align.CENTER,
        maxW = x1 - x0 - 140f)
    c.roundRect(x0 + 150, y0 + 360, x1 - 150, y0 + 500, 34f,
        GColor.rgb(18, 18, 22))
    c.rect(x0 + 362, y0 + 416, x1 - 362, y0 + 444, GColor.rgb(92, 58, 36))
    for (cx in listOf(x0 + 300, x1 - 300)) {
        val cy = y0 + 430
        c.circle(cx, cy, 62f, GColor.rgb(250, 242, 222))
        for (a in 0 until 360 step 60) {
            val rad = Math.toRadians(a.toDouble())
            c.circle(cx + 48f * cos(rad).toFloat(), cy + 48f * sin(rad).toFloat(),
                15f, GColor.rgb(38, 38, 44))
        }
        c.circle(cx, cy, 18f, GColor.rgb(214, 92, 52))
    }
    for ((sx, sy) in listOf(x0 + 36 to y0 + 36, x1 - 36 to y0 + 36,
        x0 + 36 to y1 - 36, x1 - 36 to y1 - 36)) {
        c.circle(sx, sy, 13f, GColor.rgb(190, 190, 198))
        c.ring(sx, sy, 13f, GColor.rgb(90, 90, 98), 2f)
    }
    val trap = Path().apply {
        moveTo(x0 + 190, y1); lineTo(x0 + 280, y1 - 92)
        lineTo(x1 - 280, y1 - 92); lineTo(x1 - 190, y1); close()
    }
    c.canvas.drawPath(trap, c.paint(GColor.rgb(52, 52, 60)))
    c.lyricBlock(64f, 1425f, CW - 128f, GColor.rgb(150, 70, 40),
        GColor.rgb(92, 68, 48), size = 50f)
    c.canvas.save(); c.canvas.rotate(-4f, 700f, 1650f)
    c.text("jangan di-skip ya!", 700f, 1665f, 52f, GColor.rgb(62, 122, 116),
        serifBoldItalic(), Paint.Align.CENTER)
    c.canvas.restore()
    c.progress(64f, 1760f, CW - 128f, GColor.rgb(214, 92, 52),
        GColor.argb(60, 42, 34, 24))
    c.footer(1860f, GColor.rgb(42, 34, 24))
}

/** 4 — Tiket gig. */
private fun cardTiket(c: CardCanvas) {
    val d = c.d
    c.vGradient(0f, 0f, CW, CH,
        intArrayOf(GColor.rgb(18, 16, 26), GColor.rgb(38, 20, 34)))
    listOf(180f to GColor.argb(70, 245, 166, 35),
        540f to GColor.argb(60, 214, 92, 52),
        900f to GColor.argb(60, 90, 140, 255)).forEach { (cx, col) ->
        val beam = Path().apply {
            moveTo(cx, 0f); lineTo(cx - 260, 980f); lineTo(cx + 260, 980f); close()
        }
        c.canvas.drawPath(beam, c.paint(col))
    }
    c.logo(64f, 64f, GColor.WHITE); c.badgeTopRight(62f, dark = false)
    c.text("LIVE SESSION", CW / 2, 265f, 34f, GColor.rgb(255, 205, 110),
        bold(), Paint.Align.CENTER, letterSpacing = 0.25f)
    val x0 = 64f; val y0 = 340f; val x1 = CW - 64f; val y1 = 1420f
    c.roundRect(x0 + 12, y0 + 18, x1 + 12, y1 + 18, 38f,
        GColor.argb(130, 0, 0, 0))
    c.roundRect(x0, y0, x1, y1, 38f, CREAM)
    c.canvas.save()
    c.canvas.clipPath(Path().apply {
        addRoundRect(RectF(x0, y0, x1, y1), 38f, 38f, Path.Direction.CW) })
    c.cover(RectF(x0, y0, x1, y0 + 430))
    c.canvas.restore()
    c.roundRect(x0 + 36, y0 + 36, x0 + 300, y0 + 96, 30f,
        GColor.rgb(214, 92, 52))
    c.text("ADMIT ONE", x0 + 168, y0 + 78f, 34f, GColor.WHITE, bold(),
        Paint.Align.CENTER)
    c.text(d.track.artist.uppercase(), x0 + 52, y0 + 540f, 38f,
        GColor.rgb(150, 70, 40), bold(), maxW = x1 - x0 - 104f,
        letterSpacing = 0.08f)
    c.wrapped(d.track.title, x0 + 48, y0 + 560f, x1 - x0 - 96f, 92f, INK,
        bold(), maxLines = 2, lineSpacing = 1.0f)
    val py = y0 + 830f
    var px = x0 + 40f
    while (px < x1 - 30f) {
        c.circle(px + 9f, py + 9f, 9f, GColor.rgb(205, 190, 165)); px += 44f
    }
    c.circle(x0, py + 10f, 34f, GColor.rgb(28, 22, 32))
    c.circle(x1, py + 10f, 34f, GColor.rgb(28, 22, 32))
    val dur = if (d.durationMs > 0) d.durationMs else d.track.durationMs
    val stub = listOf("ROW" to "A", "SEAT" to "14",
        "TIME" to if (dur > 0) "${fmt(d.positionMs)} / ${fmt(dur)}"
                  else fmt(d.positionMs))
    stub.forEachIndexed { i, (k, v) ->
        val x = x0 + 52 + i * 198f
        c.text(k, x, py + 100f, 26f, GColor.rgb(150, 140, 125), bold())
        c.text(v, x, py + 162f, if (i == 2) 44f else 54f, INK, bold(),
            maxW = 240f)
    }
    val rnd = kotlin.random.Random(d.track.id.hashCode() * 7)
    var bx = x1 - 250f
    while (bx < x1 - 60f) {
        val bw = listOf(4f, 7f, 11f, 16f).random(rnd)
        c.rect(bx, py + 72f, bx + bw, py + 168f, INK)
        bx += bw + listOf(5f, 8f, 12f).random(rnd)
    }
    c.lyricBlock(104f, 1500f, CW - 208f, GOLD_SOFT,
        GColor.rgb(235, 230, 240), size = 52f,
        align = Layout.Alignment.ALIGN_CENTER)
    val badge = d.badge?.uppercase()
    c.text(listOfNotNull(badge, "tanpa iklan", "lirik berjalan")
        .joinToString("  •  "), CW / 2, 1780f, 32f, GColor.WHITE, bold(),
        Paint.Align.CENTER)
    c.footer(1860f, GColor.rgb(255, 205, 110))
}

/** 5 — Editorial majalah. */
private fun cardEditorial(c: CardCanvas) {
    val d = c.d
    c.rect(0f, 0f, CW, CH, GColor.rgb(246, 243, 238))
    c.rect(0f, 0f, CW, 18f, GColor.rgb(20, 20, 22))
    c.logo(64f, 58f, GColor.rgb(20, 20, 22)); c.badgeTopRight(56f, dark = true)
    c.text("THE LISTENING ISSUE", 64f, 222f, 30f, GColor.rgb(214, 92, 52),
        bold(), letterSpacing = 0.18f)
    c.rect(64f, 243f, CW - 64f, 246f, GColor.rgb(20, 20, 22))
    var y = 270f + c.wrapped(d.track.title, 58f, 270f, CW - 116f, 128f,
        GColor.rgb(20, 20, 22), serifBoldItalic(), maxLines = 2,
        lineSpacing = 1.0f)
    y += 16f
    c.text(d.track.artist, 64f, y + 44f, 44f, GColor.rgb(214, 92, 52),
        bold(), maxW = CW - 128f)
    c.text("lagu yang menemani perjalanan pulangmu malam ini.", 64f,
        y + 100f, 38f, GColor.rgb(70, 68, 66), maxW = CW - 128f)
    val covTop = maxOf(y + 140f, 760f)
    c.rect(150f, covTop + 32f, 970f, covTop + 852f, GColor.rgb(20, 20, 22))
    c.cover(RectF(118f, covTop, 938f, covTop + 820f))
    c.canvas.drawRect(RectF(118f, covTop, 938f, covTop + 820f),
        c.paint(GColor.rgb(20, 20, 22), Paint.Style.STROKE)
            .apply { strokeWidth = 3f })
    c.canvas.save(); c.canvas.rotate(-90f, 995f, covTop + 410f)
    val cap = listOfNotNull("COVER STORY", d.badge?.uppercase())
        .joinToString(" — ")
    c.text(cap, 995f, covTop + 420f, 28f, GColor.rgb(70, 68, 66), bold(),
        Paint.Align.CENTER, maxW = 760f, letterSpacing = 0.1f)
    c.canvas.restore()
    val ly = covTop + 885f
    if (d.lyricActive != null) {
        c.wrapped("“${d.lyricActive}”", 64f, ly, CW - 128f, 52f,
            GColor.rgb(20, 20, 22), serifBoldItalic(), maxLines = 2)
        d.lyricNext?.let {
            c.text(it, 64f, ly + 118f, 40f, GColor.rgb(70, 68, 66),
                maxW = CW - 128f)
        }
    }
    c.rect(64f, 1800f, CW - 64f, 1802f, GColor.rgb(20, 20, 22))
    c.text("TUNEBOX", 64f, 1858f, 34f, GColor.rgb(20, 20, 22), bold(),
        letterSpacing = 0.15f)
    c.text("No. 01 — 2026", CW - 64f, 1858f, 32f, GColor.rgb(70, 68, 66),
        normal(), Paint.Align.RIGHT)
}

private fun renderShareCard(style: ShareCardStyle, data: ShareCardData,
                            outWidth: Int = 1080): Bitmap {
    val outHeight = outWidth * 16 / 9
    val bmp = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.scale(outWidth / CW, outHeight / CH)
    val c = CardCanvas(canvas, data)
    when (style) {
        ShareCardStyle.COVER_LIRIK -> cardCover(c)
        ShareCardStyle.VINYL -> cardVinyl(c)
        ShareCardStyle.KASET -> cardKaset(c)
        ShareCardStyle.TIKET -> cardTiket(c)
        ShareCardStyle.EDITORIAL -> cardEditorial(c)
    }
    return bmp
}

/**
 * Pemilih gaya kartu share: preview kelima gaya dari lagu yang sedang
 * diputar, ketuk gaya, lalu Bagikan membuka share sheet Android
 * (WA, IG Story, Threads, dll). Kartu final 1080x1920.
 */
@Composable
fun ShareStyleDialog(
    track: Track,
    badge: String?,
    positionMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(ShareCardStyle.COVER_LIRIK) }
    var previews by remember(track.id) {
        mutableStateOf<Map<ShareCardStyle, Bitmap>?>(null)
    }
    var cardData by remember(track.id) { mutableStateOf<ShareCardData?>(null) }
    var sharing by remember { mutableStateOf(false) }

    LaunchedEffect(track.id) {
        val lyric = withTimeoutOrNull(2_500) {
            runCatching { Lyrics.fetch(track) }.getOrNull()
        }
        val lines = lyric?.lines?.filter { it.text.isNotBlank() }.orEmpty()
        val activeIdx = if (lyric?.synced == true)
            lines.indexOfLast { it.timeMs <= positionMs } else 0
        val data = ShareCardData(
            track = track, badge = badge, positionMs = positionMs,
            durationMs = durationMs,
            lyricActive = lines.getOrNull(activeIdx.coerceAtLeast(0))
                ?.text?.trim()?.takeIf { it.isNotEmpty() },
            lyricNext = lines.getOrNull(activeIdx.coerceAtLeast(0) + 1)
                ?.text?.trim()?.takeIf { it.isNotEmpty() },
            cover = ArtCache.load(track.artworkUrl, targetPx = 512),
        )
        cardData = data
        previews = withContext(Dispatchers.Default) {
            ShareCardStyle.entries.associateWith {
                renderShareCard(it, data, outWidth = 270)
            }
        }
    }

    TuneAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bagikan lagu", color = TextHi) },
        text = {
            Column {
                Text("Pilih gaya kartu, lalu bagikan ke WA, IG Story, " +
                    "Threads, atau aplikasi lain.", color = TextLo,
                    fontSize = 13.sp)
                Spacer(Modifier.height(14.dp))
                val pv = previews
                if (pv == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = Accent,
                            modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Menyiapkan kartu…", color = TextLo)
                    }
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ShareCardStyle.entries.forEach { style ->
                            Column(horizontalAlignment =
                                Alignment.CenterHorizontally) {
                                Image(
                                    pv.getValue(style).asImageBitmap(), style.label,
                                    Modifier.width(96.dp).height(171.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(
                                            if (style == selected) 3.dp else 1.dp,
                                            if (style == selected) Accent
                                            else Outline,
                                            RoundedCornerShape(12.dp))
                                        .clickable { selected = style },
                                    contentScale = ContentScale.Crop)
                                Spacer(Modifier.height(6.dp))
                                Text(style.label, fontSize = 12.sp,
                                    color = if (style == selected) Accent
                                            else TextLo,
                                    fontWeight = if (style == selected)
                                        FontWeight.Bold else FontWeight.Normal,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = previews != null && !sharing,
                onClick = {
                    val data = cardData ?: return@TextButton
                    sharing = true
                    scope.launch {
                        val intent = withContext(Dispatchers.IO) {
                            runCatching {
                                val bmp = renderShareCard(selected, data)
                                val dir = java.io.File(context.cacheDir, "share")
                                    .apply { mkdirs() }
                                val file = java.io.File(dir,
                                    "share-card-${selected.name.lowercase()}.png")
                                java.io.FileOutputStream(file).use { out ->
                                    bmp.compress(Bitmap.CompressFormat.PNG,
                                        100, out)
                                }
                                val uri = androidx.core.content.FileProvider
                                    .getUriForFile(context,
                                        context.packageName + ".fileprovider", file)
                                android.content.Intent(
                                    android.content.Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(
                                        android.content.Intent.EXTRA_STREAM, uri)
                                    putExtra(android.content.Intent.EXTRA_TEXT,
                                        "\"${track.title}\" — ${track.artist} · Tunebox")
                                    addFlags(android.content.Intent
                                        .FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            }.getOrNull()
                        }
                        sharing = false
                        if (intent != null) {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent.createChooser(
                                        intent, "Bagikan kartu lagu")
                                        .addFlags(android.content.Intent
                                            .FLAG_GRANT_READ_URI_PERMISSION))
                            }
                            onDismiss()
                        }
                    }
                }) {
                Text(if (sharing) "Menyiapkan…" else "Bagikan",
                    color = Accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal", color = TextLo) }
        },
    )
}
