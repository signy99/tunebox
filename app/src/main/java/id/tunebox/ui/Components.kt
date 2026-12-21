package id.tunebox.ui

import androidx.compose.ui.draw.blur

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.tunebox.data.Entity
import id.tunebox.data.EntityType
import id.tunebox.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext


/** Cache bitmap cover, dibatasi byte (16 MB). 1.0.0: dedupe per URL
 *  (URL sama tidak diunduh berkali-kali), semaphore maks 4 unduhan
 *  bersamaan, OkHttp dengan timeout, decode sesuai ukuran tampil
 *  (bucket 128/256/512) — lonjakan memori in-flight terkendali. */
object ArtCache {
    private const val MAX_KB = 12 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val semaphore = kotlinx.coroutines.sync.Semaphore(4)
    private val inFlight = mutableMapOf<String, kotlinx.coroutines.Deferred<Bitmap?>>()
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val client = id.tunebox.data.InnerTube.httpClient.newBuilder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** Isi cache manual (Paparazzi: cover uji tanpa jaringan). */
    internal fun seedCache(url: String, bmp: Bitmap) {
        for (px in listOf(128, 256, 512)) cache.put("$url@$px", bmp)
    }

    fun trim(level: Int) {
        runCatching {
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) cache.evictAll()
            else cache.trimToSize(MAX_KB / 2)
        }
    }
    private fun bucket(targetPx: Int): Int = when {
        targetPx <= 128 -> 128
        targetPx <= 256 -> 256
        else -> 512
    }

    suspend fun load(url: String?, targetPx: Int = 512): Bitmap? {
        if (url == null) return null
        val px = bucket(targetPx)
        val key = "$url@$px"
        cache.get(key)?.let { return it }
        val deferred = synchronized(inFlight) {
            inFlight.getOrPut(key) {
                scope.async {
                    semaphore.withPermit {
                        runCatching {
                            val req = okhttp3.Request.Builder().url(url).build()
                            val bytes = client.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) return@runCatching null
                                resp.body?.bytes()
                            } ?: return@runCatching null
                            val bounds = BitmapFactory.Options()
                                .apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            val opts = BitmapFactory.Options().apply {
                                inSampleSize = id.tunebox.data.ImageSizing.sampleSize(
                                    bounds.outWidth, bounds.outHeight, px)
                                inPreferredConfig = Bitmap.Config.RGB_565
                            }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        }.getOrNull()
                    }
                }.also { d ->
                    d.invokeOnCompletion { synchronized(inFlight) { inFlight.remove(key) } }
                }
            }
        }
        val bmp = deferred.await()
        if (bmp != null) cache.put(key, bmp)
        return bmp
    }
}

/** Bitmap mungil untuk latar blur: blur layar penuh dari bitmap besar
 *  membebani GPU/memori tiap lagu; versi 72px terlihat sama setelah
 *  diburamkan tapi jauh lebih ringan. */
@Composable
fun rememberBlurredArtwork(url: String?): Bitmap? {
    val bmp = rememberArtwork(url)
    return remember(bmp) {
        bmp?.let {
            runCatching {
                val w = 72
                val h = (72f * it.height / it.width.coerceAtLeast(1)).toInt().coerceIn(24, 128)
                Bitmap.createScaledBitmap(it, w, h, true)
            }.getOrNull()
        }
    }
}

@Composable
fun rememberArtwork(url: String?, targetPx: Int = 512): Bitmap? {
    var bmp by remember(url, targetPx) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url, targetPx) { bmp = ArtCache.load(url, targetPx) }
    return bmp
}

@Composable
fun Artwork(url: String?, size: Int, radius: Int = 10, circle: Boolean = false) {
    val bmp = rememberArtwork(url, targetPx = size * 3)
    val shape = if (circle) CircleShape else RoundedCornerShape(radius.dp)
    Box(
        Modifier.size(size.dp).clip(shape)
            .background(Brush.linearGradient(listOf(Surface2, Accent.copy(alpha = 0.35f)))),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            val alpha by animateFloatAsState(1f, label = "artFade")
            Image(it.asImageBitmap(), null,
                Modifier.fillMaxSize().scale(0.98f + 0.02f * alpha),
                contentScale = ContentScale.Crop, alpha = alpha)
        }
            ?: Icon(if (circle) Icons.Filled.Person else Icons.Filled.MusicNote,
                null, tint = TextLo)
    }
}

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * Gesture back geser dari tepi kiri layar (seperti permintaan boss):
 * mulai drag di 40dp tepi kiri, geser >90dp -> kembali, dengan
 * konten mengikuti jari. Predictive back sistem juga aktif via manifest.
 */
@Composable
fun SwipeBackBox(onBack: () -> Unit, content: @Composable () -> Unit) {
    var dragX by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val edgePx = with(density) { 40.dp.toPx() }
    val thresholdPx = with(density) { 90.dp.toPx() }
    val animated by animateFloatAsState(dragX, label = "swipeBack")
    Box(
        Modifier.fillMaxSize()
            .offset(x = with(density) { animated.toDp() })
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> if (offset.x > edgePx) dragX = -1f },
                    onDragEnd = {
                        if (dragX > thresholdPx) onBack()
                        dragX = 0f
                    },
                    onDragCancel = { dragX = 0f },
                ) { _, dragAmount ->
                    if (dragX >= 0f) dragX = (dragX + dragAmount).coerceAtLeast(0f)
                }
            }
    ) { content() }
}

@Composable
fun TrackRow(
    track: Track,
    highlighted: Boolean = false,
    number: Int? = null,
    onArtist: ((String) -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text("$number", color = if (highlighted) Accent else TextLo,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(30.dp))
        } else {
            Artwork(track.artworkUrl, 50, radius = 10)
            Spacer(Modifier.width(13.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.SemiBold,
                color = if (highlighted) Accent else TextHi)
            val artistId = track.artistId
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = TextLo,
                modifier = if (onArtist != null && artistId != null)
                    Modifier.clickable { onArtist(artistId) } else Modifier)
        }
        if (highlighted) Icon(Icons.Filled.PlayCircleFilled, null, tint = Accent,
            modifier = Modifier.size(20.dp).padding(end = 4.dp))
        if (track.durationMs > 0) Text(fmtTime(track.durationMs),
            style = MaterialTheme.typography.bodySmall, color = TextLo)
    }
}

@Composable
fun EntityCard(entity: Entity, width: Int = 140, onClick: () -> Unit) {
    Column(Modifier.width(width.dp).clickable { onClick() }) {
        Artwork(entity.artworkUrl, width, radius = 14,
            circle = entity.type == EntityType.ARTIST)
        Spacer(Modifier.height(8.dp))
        Text(entity.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold, color = TextHi)
        if (entity.subtitle.isNotEmpty()) Text(entity.subtitle, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = TextLo)
    }
}

@Composable
fun EntityRow(entity: Entity, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(entity.artworkUrl, 52, circle = entity.type == EntityType.ARTIST)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entity.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold, color = TextHi)
            if (entity.subtitle.isNotEmpty()) Text(entity.subtitle, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = TextLo)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = TextLo)
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextHi,
        modifier = Modifier.padding(start = 20.dp, top = 24.dp, bottom = 12.dp))
}

@Composable
fun PlayShuffleButtons(onPlay: () -> Unit, onShuffle: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onPlay,
            colors = ButtonDefaults.buttonColors(containerColor = Accent),
            shape = RoundedCornerShape(50),
            modifier = Modifier.height(48.dp).shadow(8.dp, RoundedCornerShape(50)),
        ) {
            Icon(Icons.Filled.PlayArrow, null, tint = OnAccent)
            Spacer(Modifier.width(6.dp))
            Text("Putar", color = OnAccent, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onShuffle,
            shape = RoundedCornerShape(50),
            modifier = Modifier.height(48.dp),
        ) {
            Icon(Icons.Filled.Shuffle, null, tint = Accent)
            Spacer(Modifier.width(6.dp))
            Text("Acak", color = TextHi, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) {
        CircularProgressIndicator(color = Accent)
    }
}

@Composable
fun ErrorText(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(16.dp))
}

/** Warna rata-rata cover (untuk bar mini player & gradasi). */
fun coverColor(bmp: Bitmap?): Color {
    if (bmp == null) return Surface2
    return try {
        val small = Bitmap.createScaledBitmap(bmp, 8, 8, true)
        var r = 0L; var g = 0L; var b = 0L
        for (x in 0 until 8) for (y in 0 until 8) {
            val px = small.getPixel(x, y)
            r += android.graphics.Color.red(px)
            g += android.graphics.Color.green(px)
            b += android.graphics.Color.blue(px)
        }
        Color((r / 64).toInt(), (g / 64).toInt(), (b / 64).toInt())
    } catch (e: Exception) { Surface2 }
}

/** Warna glow cover 1.0.6: rata-rata tertimbang piksel paling
 *  jenuh (bukan rata-rata semua piksel — teks putih cover membuat
 *  warna kusam abu-cokelat), lalu saturasi dinaikkan dan terang
 *  dijaga agar glow jelas di latar gelap tanpa jadi neon. */
fun vividCoverColor(bmp: Bitmap?): Color {
    if (bmp == null) return Surface2
    return try {
        val small = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        var r = 0.0; var g = 0.0; var b = 0.0; var wSum = 0.0
        val hsv = FloatArray(3)
        for (x in 0 until 16) for (y in 0 until 16) {
            val px = small.getPixel(x, y)
            android.graphics.Color.colorToHSV(px, hsv)
            // Bobot: jenuh + terang menang; putih/abu/hitam nyaris nol.
            val w = (hsv[1] * hsv[1]) * (0.25 + 0.75 * hsv[2])
            if (w < 0.01) continue
            r += android.graphics.Color.red(px) * w
            g += android.graphics.Color.green(px) * w
            b += android.graphics.Color.blue(px) * w
            wSum += w
        }
        if (wSum <= 0.0) return coverColor(bmp)
        val base = android.graphics.Color.rgb(
            (r / wSum).toInt().coerceIn(0, 255),
            (g / wSum).toInt().coerceIn(0, 255),
            (b / wSum).toInt().coerceIn(0, 255))
        android.graphics.Color.colorToHSV(base, hsv)
        hsv[1] = (hsv[1] * 1.55f).coerceIn(0.45f, 0.92f)
        hsv[2] = hsv[2].coerceIn(0.48f, 0.88f)
        Color(android.graphics.Color.HSVToColor(hsv))
    } catch (e: Exception) { coverColor(bmp) }
}

/** Warna aksen dari cover: seperti vividCoverColor, tapi null bila
 *  cover nyaris tak berwarna (putih/abu/hitam) agar pemanggil bisa
 *  jatuh ke aksen tema — bukan aksen abu kusam. */
fun coverAccentColor(bmp: Bitmap?): Color? {
    if (bmp == null) return null
    return try {
        val small = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        var r = 0.0; var g = 0.0; var b = 0.0; var wSum = 0.0
        val hsv = FloatArray(3)
        for (x in 0 until 16) for (y in 0 until 16) {
            val px = small.getPixel(x, y)
            android.graphics.Color.colorToHSV(px, hsv)
            val w = (hsv[1] * hsv[1]) * (0.25 + 0.75 * hsv[2])
            if (w < 0.01) continue
            r += android.graphics.Color.red(px) * w
            g += android.graphics.Color.green(px) * w
            b += android.graphics.Color.blue(px) * w
            wSum += w
        }
        // Ambang total bobot: cover berwarna sungguhan jauh di atas ini.
        if (wSum < 2.0) return null
        val base = android.graphics.Color.rgb(
            (r / wSum).toInt().coerceIn(0, 255),
            (g / wSum).toInt().coerceIn(0, 255),
            (b / wSum).toInt().coerceIn(0, 255))
        android.graphics.Color.colorToHSV(base, hsv)
        hsv[1] = (hsv[1] * 1.35f).coerceIn(0.40f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.50f, 0.90f)
        Color(android.graphics.Color.HSVToColor(hsv))
    } catch (e: Exception) { null }
}

/** Aksen player mengikuti cover lagu aktif, transisi halus 700ms
 *  saat ganti lagu; fallback aksen tema bila cover belum termuat /
 *  tak berwarna. Bitmap dari cache yang sama dengan komponen gambar
 *  (rememberBlurredArtwork), tanpa dependensi baru. */
@Composable
fun rememberCoverAccent(artworkUrl: String?): Color {
    val bmp = rememberBlurredArtwork(artworkUrl)
    val target = remember(bmp, TuneTheme.kind) {
        coverAccentColor(bmp) ?: Accent
    }
    val accent by animateColorAsState(target, tween(700), label = "coverAccent")
    return accent
}

/** Latar aplikasi per tema (1.0.1). Glass Blur: gradasi abu netral
 *  terang-ke-gelap + bokeh abu samar supaya kartu translusen terasa
 *  kaca, bukan hitam flat. Elegan: charcoal vignette ice blue sangat
 *  tipis. Minimal: putih bersih. */
@Composable
fun AppBackground(artworkUrl: String? = null, content: @Composable () -> Unit) {
    val p = TuneTheme.palette
    Box(Modifier.fillMaxSize()) {
        when {
            p.glass -> {
                // Desain blur disetujui boss 21 Des: cover lagu sedang
                // diputar jadi latar blur penuh edge-to-edge (warna asli,
                // bukan abu), gradasi gelap makin pekat ke bawah agar
                // teks putih kontras tinggi; kartu kaca di atasnya.
                Box(Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(
                        Color(0xFF4A2418), Color(0xFF2A1A20),
                        Color(0xFF171216), Color(0xFF0E0C10)))))
                val blurBmp = rememberBlurredArtwork(artworkUrl)
                blurBmp?.let {
                    Image(it.asImageBitmap(), null,
                        Modifier.fillMaxSize().blur(48.dp),
                        contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(
                        Color.Black.copy(alpha = 0.18f),
                        Color.Black.copy(alpha = 0.38f),
                        Color.Black.copy(alpha = 0.72f),
                        Color(0xFF0B090D).copy(alpha = 0.94f)))))
            }
            p.dark -> Box(Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xFF10151B), Bg, Bg))))
            else -> Box(Modifier.fillMaxSize().background(Bg))
        }
        content()
    }
}

/** Judul section ala mockup: label kiri, "Lihat semua" aksen kanan. */
@Composable
fun SectionHeader(title: String, action: String? = "Lihat semua",
                  onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp,
        top = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextHi,
            modifier = Modifier.weight(1f))
        if (action != null) Text(action, color = Accent, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = if (onAction != null) Modifier.clickable { onAction() }
                else Modifier)
    }
}

/** Chip pill mockup: terpilih = aksen tema, bukan ungu Material. */
@Composable
fun TuneChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) ChipSelectedBg else ChipBg, label = "chipBg")
    val fg by animateColorAsState(
        if (selected) ChipSelectedFg else TextHi, label = "chipFg")
    Box(Modifier.clip(RoundedCornerShape(50))
        .background(bg)
        .then(if (selected) Modifier else Modifier.border(
            1.dp, Outline, RoundedCornerShape(50)))
        .clickable { onClick() }
        .padding(horizontal = 16.dp, vertical = 9.dp)) {
        Text(label, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg)
    }
}

/** Search pill mockup Home/Cari. */
@Composable
fun SearchPill(placeholder: String = "Cari lagu, artis, atau album…",
               onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(50))
        .background(if (TuneTheme.palette.glass) Color.White.copy(alpha = 0.14f)
            else Surface2)
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
        .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Search, null, tint = TextLo, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(placeholder, color = TextLo, fontSize = 14.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

/** Kartu berkelompok Pengaturan/Library ala mockup: radius 20,
 *  permukaan kartu tema, border hairline. */
@Composable
fun GroupCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .background(CardBg)
        .border(1.dp, Outline.copy(alpha = 0.7f), RoundedCornerShape(20.dp))
        .padding(vertical = 6.dp), content = content)
}

@Composable
fun GroupDivider() {
    Box(Modifier.fillMaxWidth().padding(start = 62.dp, end = 16.dp)
        .height(1.dp).background(Outline.copy(alpha = 0.6f)))
}

/** Baris lagu rekomendasi mockup: cover kecil, judul/artis, durasi,
 *  hati favorit. */
@Composable
fun RecommendationRow(track: Track, highlighted: Boolean = false,
                      onArtist: ((String) -> Unit)? = null,
                      onClick: () -> Unit) {
    var favTick by remember(track.id) { mutableStateOf(0) }
    val isFav = remember(track.id, favTick) {
        id.tunebox.data.LibraryStore.isFavorite(track.id) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rowScale by animateFloatAsState(if (pressed) 0.98f else 1f,
        spring(dampingRatio = 0.6f), label = "rowPress")
    Row(Modifier.fillMaxWidth().scale(rowScale)
        .clickable(interactionSource = interaction, indication = null) { onClick() }
        .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Artwork(track.artworkUrl, 50, radius = 10)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp,
                fontWeight = if (highlighted) FontWeight.Bold else FontWeight.SemiBold,
                color = if (highlighted) Accent else TextHi)
            val aid = track.artistId
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, color = TextLo,
                modifier = if (onArtist != null && aid != null)
                    Modifier.clickable { onArtist(aid) } else Modifier)
        }
        if (track.durationMs > 0) Text(fmtTime(track.durationMs),
            fontSize = 13.sp, color = TextLo)
        IconButton(onClick = {
            id.tunebox.data.LibraryStore.toggleFavorite(track); favTick++
        }, modifier = Modifier.size(40.dp)) {
            val heartScale by animateFloatAsState(if (isFav) 1.25f else 1f,
                spring(dampingRatio = 0.35f, stiffness = 400f), label = "heartPop")
            Icon(if (isFav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                if (isFav) "Hapus favorit" else "Tambah favorit",
                tint = if (isFav) Accent else TextLo,
                modifier = Modifier.size(20.dp).scale(heartScale))
        }
    }
}

/** Kartu "Baru diputar" mockup: cover dengan judul di dalam bawah. */
@Composable
fun RecentCard(track: Track, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(if (pressed) 0.96f else 1f,
        spring(dampingRatio = 0.55f), label = "cardPress")
    Box(Modifier.width(132.dp).height(150.dp).scale(cardScale)
        .clip(RoundedCornerShape(16.dp))
        .clickable(interactionSource = interaction, indication = null) { onClick() }) {
        val bmp = rememberArtwork(track.artworkUrl, targetPx = 396)
        if (bmp != null) Image(bmp.asImageBitmap(), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(Surface2),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MusicNote, null, tint = TextLo)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.72f)))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(track.title, color = Color.White, fontSize = 14.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = Color.White.copy(alpha = 0.82f),
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Hero "Lanjut dengarkan" 1.0.4: cover lebar, play besar, progres
 *  terakhir. Cover decode dibatasi 720px agar memori ramping. */
@Composable
fun HeroCard(track: Track, label: String, positionMs: Long, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.98f else 1f,
        spring(dampingRatio = 0.6f), label = "heroPress")
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(196.dp)
        .scale(scale).clip(RoundedCornerShape(22.dp))
        .background(Surface2)
        .clickable(interactionSource = interaction, indication = null) { onClick() }) {
        val bmp = rememberArtwork(track.artworkUrl, targetPx = 720)
        if (bmp != null) Image(bmp.asImageBitmap(), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(alpha = 0.18f), Color.Transparent,
            Color.Black.copy(alpha = 0.78f)))))
        Column(Modifier.align(Alignment.BottomStart)
            .padding(start = 18.dp, end = 84.dp, bottom = 16.dp)) {
            Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Text(track.title, color = Color.White, fontSize = 22.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp))
            Text(track.artist, color = Color.White.copy(alpha = 0.82f),
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (positionMs > 1_000 && track.durationMs > 0) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.30f))) {
                    val frac = (positionMs.toFloat() / track.durationMs)
                        .coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight()
                        .clip(RoundedCornerShape(50)).background(Color.White))
                }
                Text("Lanjut dari ${fmtTime(positionMs)}",
                    color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(16.dp).size(54.dp)
            .clip(CircleShape).background(GoldBadge),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, "Putar", tint = Color(0xFF1A1405),
                modifier = Modifier.size(30.dp))
        }
    }
}

/** Kartu suasana 1.0.4: monokrom aksen tema (bukan pelangi). */
@Composable
fun MoodCard(name: String, subtitle: String,
             icon: androidx.compose.ui.graphics.vector.ImageVector,
             loading: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f,
        spring(dampingRatio = 0.55f), label = "moodPress")
    Box(Modifier.width(154.dp).height(92.dp).scale(scale)
        .clip(RoundedCornerShape(18.dp))
        .background(Brush.linearGradient(listOf(
            Accent.copy(alpha = if (TuneTheme.palette.dark) 0.34f else 0.16f),
            Surface2)))
        .border(1.dp, Outline.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
        .clickable(interactionSource = interaction, indication = null) { onClick() }
        .padding(14.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            if (loading) CircularProgressIndicator(color = Accent,
                strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            else Icon(icon, null, tint = Accent, modifier = Modifier.size(24.dp))
            Column {
                Text(name, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = TextHi, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 11.sp, color = TextLo, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Baris chart 1.0.4: nomor besar, cover, judul/artis, durasi. */
@Composable
fun ChartRow(rank: Int, track: Track, onArtist: ((String) -> Unit)? = null,
             onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.98f else 1f,
        spring(dampingRatio = 0.6f), label = "chartPress")
    Row(Modifier.fillMaxWidth().scale(scale)
        .clickable(interactionSource = interaction, indication = null) { onClick() }
        .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("$rank", fontSize = 26.sp, fontWeight = FontWeight.Bold,
            color = if (rank <= 3) Accent else TextLo,
            modifier = Modifier.width(38.dp))
        Artwork(track.artworkUrl, 48, radius = 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextHi)
            val aid = track.artistId
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, color = TextLo,
                modifier = if (onArtist != null && aid != null)
                    Modifier.clickable { onArtist(aid) } else Modifier)
        }
        if (track.durationMs > 0) Text(fmtTime(track.durationMs),
            fontSize = 13.sp, color = TextLo)
    }
}


/** Sampul playlist mosaik 4 cover (1.0.4), decode kecil 162px. */
@Composable
fun MosaicArtwork(urls: List<String?>, size: Int = 54) {
    val picks = urls.filterNotNull().distinct().take(4)
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(12.dp))
        .background(Surface2)) {
        when {
            picks.size >= 4 -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f)) {
                    MosaicCell(picks[0], Modifier.weight(1f).fillMaxHeight())
                    MosaicCell(picks[1], Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.weight(1f)) {
                    MosaicCell(picks[2], Modifier.weight(1f).fillMaxHeight())
                    MosaicCell(picks[3], Modifier.weight(1f).fillMaxHeight())
                }
            }
            picks.isNotEmpty() -> {
                val bmp = rememberArtwork(picks[0], targetPx = 216)
                if (bmp != null) Image(bmp.asImageBitmap(), null,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.QueueMusic, null, tint = Accent,
                    modifier = Modifier.size(26.dp))
            }
        }
    }
}

@Composable
private fun MosaicCell(url: String, modifier: Modifier) {
    val bmp = rememberArtwork(url, targetPx = 162)
    Box(modifier.background(Surface2)) {
        if (bmp != null) Image(bmp.asImageBitmap(), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/**
 * Dialog Tunebox 1.0.5: permukaan BURAM (opaque) di semua tema +
 * hairline border + scrim gelap. Menggantikan AlertDialog bawaan yang
 * di tema Glass Blur memakai kartu kaca translusen sehingga teks latar
 * tembus dan dialog tidak terbaca (screenshot boss 18 Des 13:14).
 * Efek glass hanya untuk kartu di layar, bukan lapisan popup.
 */
@Composable
fun TuneAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest) {
        // Gelapkan latar di belakang dialog agar fokus ke popup.
        val view = androidx.compose.ui.platform.LocalView.current
        SideEffect {
            val window = (view.parent as?
                androidx.compose.ui.window.DialogWindowProvider)?.window
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(0.7f)
        }
        TuneDialogSurface(title, text, confirmButton, dismissButton)
    }
}

/** Isi permukaan dialog; terpisah agar bisa di-render Paparazzi. */
@Composable
fun TuneDialogSurface(
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = DialogBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
        shadowElevation = 12.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(24.dp)) {
            CompositionLocalProvider(LocalContentColor provides TextHi) {
                Box {
                    ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                }
            }
            Spacer(Modifier.height(16.dp))
            CompositionLocalProvider(LocalContentColor provides TextLo) {
                Box {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                dismissButton()
                Spacer(Modifier.width(8.dp))
                confirmButton()
            }
        }
    }
}
