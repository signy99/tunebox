package id.tunebox.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import id.tunebox.data.LibraryStore
import id.tunebox.data.Lyrics
import id.tunebox.data.LyricsResult
import id.tunebox.player.PlayerUiState
import id.tunebox.player.RepeatMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Latar player per tema. 1.0.6: glow warna cover BERANI dan jelas
 *  (bukti boss 18 Des: glow lama alpha 0,42 warna rata-rata kusam
 *  hampir tak terlihat, Glass malah tanpa glow). Warna diambil dari
 *  piksel paling jenuh cover (vividCoverColor) dari bitmap mungil
 *  72px — memori tetap ramping, tanpa blur full-screen berat.
 *  Pusat glow di belakang cover (atas), menyebar ke latar atas,
 *  transisi warna halus saat ganti lagu. */
@Composable
private fun PlayerBackground(artworkUrl: String?) {
    val palette = TuneTheme.palette
    Box(Modifier.fillMaxSize().background(Bg))
    if (palette.glass) {
        val blurBmp = rememberBlurredArtwork(artworkUrl)
        blurBmp?.let {
            Image(it.asImageBitmap(), null,
                Modifier.fillMaxSize().blur(48.dp), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(
                Color.Black.copy(alpha = 0.15f),
                Color.Black.copy(alpha = 0.45f),
                Color(0xFF0B090D).copy(alpha = 0.92f)))))
    } else if (palette.dark) {
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF10151B), Bg, Bg))))
    }
    // Glow warna cover di SEMUA tema (Glass termasuk).
    val glowBmp = rememberBlurredArtwork(artworkUrl)
    val target = vividCoverColor(glowBmp)
    // Warna pertama langsung tampil begitu cover termuat (key
    // me-reset state animasi ke warna target) — animasi dari abu
    // membuat glow terlihat "tidak ada" di awal; ganti lagu
    // berikutnya baru transisi halus 700ms.
    key(glowBmp != null) {
    val glow by animateColorAsState(target, tween(700), label = "coverGlow")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        // Halo radial besar berpusat di belakang cover.
        Box(Modifier.fillMaxSize().background(
            Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to glow.copy(alpha = if (palette.dark) 0.88f else 0.42f),
                    0.45f to glow.copy(alpha = if (palette.dark) 0.52f else 0.24f),
                    0.75f to glow.copy(alpha = if (palette.dark) 0.20f else 0.10f),
                    1.0f to Color.Transparent),
                center = Offset(w / 2f, h * 0.30f),
                radius = w * 1.05f)))
        // Sapuan warna dari atas agar latar atas ikut berwarna.
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(
                glow.copy(alpha = if (palette.dark) 0.38f else 0.18f),
                Color.Transparent))))
    }
    }
}

@Composable
fun PlayerScreen(
    state: PlayerUiState,
    positionFlow: StateFlow<Long>,
    badge: String?,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Long) -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onArtist: (String) -> Unit,
    onQueue: () -> Unit,
    onLyrics: () -> Unit,
    onClose: () -> Unit,
    onDownload: () -> Unit = {},
    onSleepTimer: (Int) -> Unit = {},
) {
    val track = state.current ?: return
    val positionMs by positionFlow.collectAsState()
    val isLoading = state.isLoading || state.playbackState == "BUFFERING"
    var favTick by remember { mutableStateOf(0) }
    val isFav = remember(track.id, favTick) { LibraryStore.isFavorite(track.id) }
    val isDownloaded = remember(track.id, state.downloadingIds) {
        LibraryStore.downloadFile(track.id) != null }
    var playlistDialog by remember { mutableStateOf(false) }
    var menuDialog by remember { mutableStateOf(false) }
    var detailDialog by remember { mutableStateOf(false) }
    var sleepDialog by remember { mutableStateOf(false) }
    var focusMode by remember { mutableStateOf(false) }
    var shareDialog by remember { mutableStateOf(false) }
    // Aksen mengikuti cover lagu aktif (fallback aksen tema).
    val accent = rememberCoverAccent(track.artworkUrl)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var dragX by remember(track.id) { mutableFloatStateOf(0f) }
    var dragY by remember(track.id) { mutableFloatStateOf(0f) }

    if (focusMode) {
        FocusModeScreen(state, positionFlow, onToggle, onNext, onPrev,
            onClose = { focusMode = false })
        return
    }

    SwipeBackBox(onBack = onClose) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Bg)) {
            val coverHeight = maxHeight * 0.46f
            Column(Modifier.fillMaxSize()) {
                // Cover full-bleed MENEMPEL menyatu background (aturan
                // boss 20 Des): tepi ke tepi, bawah memudar gradasi
                // ke latar, tanpa kartu/border/bayangan melayang.
                Box(Modifier.fillMaxWidth().height(coverHeight)
                    .pointerInput(track.id) {
                        detectTapGestures(
                            onDoubleTap = {
                                haptic.performHapticFeedback(
                                    HapticFeedbackType.LongPress); onToggle() },
                            onLongPress = {
                                haptic.performHapticFeedback(
                                    HapticFeedbackType.LongPress)
                                menuDialog = true })
                    }
                    .pointerInput(track.id) {
                        val hThresh = with(density) { 80.dp.toPx() }
                        val vThresh = with(density) { 100.dp.toPx() }
                        detectDragGestures(
                            onDragEnd = {
                                val ax = abs(dragX); val ay = abs(dragY)
                                when {
                                    ax >= ay && dragX < -hThresh -> onNext()
                                    ax >= ay && dragX > hThresh -> onPrev()
                                    ay > ax && dragY > vThresh -> onClose()
                                    ay > ax && dragY < -vThresh -> onLyrics()
                                }
                                dragX = 0f; dragY = 0f
                            },
                            onDragCancel = { dragX = 0f; dragY = 0f },
                        ) { change, amount ->
                            change.consume(); dragX += amount.x; dragY += amount.y
                        }
                    }) {
                    AnimatedContent(targetState = track, label = "coverFull",
                        transitionSpec = {
                            val dir = state.direction
                            (slideInHorizontally { dir * it / 3 } + fadeIn())
                                .togetherWith(
                                    slideOutHorizontally { -dir * it / 3 } + fadeOut())
                        }) { shown ->
                        val bmp = rememberArtwork(shown.artworkUrl, targetPx = 1080)
                        Box(Modifier.fillMaxSize().background(Surface2)) {
                            bmp?.let {
                                Image(it.asImageBitmap(), null,
                                    Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop)
                            } ?: Box(Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.MusicNote, null, tint = TextLo,
                                    modifier = Modifier.size(72.dp))
                            }
                            // Gradasi menyatu: atas scrim tipis buat
                            // header, bawah memudar penuh ke latar.
                            Box(Modifier.fillMaxSize().background(
                                Brush.verticalGradient(listOf(
                                    Color.Black.copy(alpha = 0.45f),
                                    Color.Transparent,
                                    Color.Transparent,
                                    Bg.copy(alpha = 0.55f),
                                    Bg))))
                        }
                    }
                    Row(Modifier.fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.Filled.KeyboardArrowDown, "Tutup",
                                tint = Color.White, modifier = Modifier.size(32.dp))
                        }
                        Column(Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("S E D A N G   D I P U T A R",
                                color = Color.White.copy(alpha = 0.75f),
                                fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            if (state.contextLabel.isNotEmpty())
                                Text(state.contextLabel, color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = onQueue) {
                            Icon(Icons.Filled.QueueMusic, "Antrian",
                                tint = Color.White)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().weight(1f)
                    .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    AnimatedContent(targetState = track, label = "titleAnim",
                        transitionSpec = {
                            val dir = state.direction
                            (slideInHorizontally { dir * it / 4 } + fadeIn())
                                .togetherWith(
                                    slideOutHorizontally { -dir * it / 4 } + fadeOut())
                        }) { shown ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(shown.title, fontSize = 27.sp,
                                fontFamily = TitleFont, fontWeight = FontWeight.Bold,
                                color = TextHi, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center)
                            Spacer(Modifier.height(4.dp))
                            val aid = shown.artistId
                            Text(shown.artist, color = accent, fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = if (aid != null)
                                    Modifier.clickable { onArtist(aid) }
                                else Modifier)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    badge?.let {
                        Surface(shape = RoundedCornerShape(50),
                            color = GoldBadge.copy(alpha = 0.14f),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp, GoldBadge.copy(alpha = 0.75f)),
                            modifier = Modifier.clickable { detailDialog = true }) {
                            Text(it.uppercase() + " · MODE PURE",
                                color = GoldBadge, fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(
                                    horizontal = 14.dp, vertical = 6.dp))
                        }
                    }
                    if (isLoading) {
                        Spacer(Modifier.height(8.dp))
                        Text(if (state.waitingForNetwork) "Menunggu koneksi…"
                            else "Menyambungkan…", color = TextLo, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
                        ActionItem(
                            if (isFav) Icons.Filled.Favorite
                            else Icons.Filled.FavoriteBorder,
                            "Suka", if (isFav) accent else TextHi) {
                            LibraryStore.toggleFavorite(track); favTick++ }
                        ActionItem(Icons.Filled.PlaylistAdd, "Playlist", TextHi) {
                            playlistDialog = true }
                        ActionItem(
                            if (isDownloaded) Icons.Filled.DownloadDone
                            else Icons.Filled.Download,
                            "Unduh", if (isDownloaded) accent else TextHi,
                            loading = track.id in state.downloadingIds) {
                            if (!isDownloaded) onDownload() }
                        ActionItem(Icons.Filled.Lyrics, "Lirik", TextHi) {
                            onLyrics() }
                        ActionItem(Icons.Filled.Share, "Bagikan", TextHi) {
                            shareDialog = true }
                        ActionItem(Icons.Filled.Bedtime, "Timer",
                            if (state.sleepEndsAtMs > 0 || state.sleepAtTrackEnd)
                                GoldBadge else TextHi) { sleepDialog = true }
                        ActionItem(Icons.Filled.Nightlight, "Fokus", TextHi) {
                            focusMode = true }
                    }
                    Spacer(Modifier.weight(1f))
                    WaveformSeek(track.id, positionMs, state.durationMs, onSeek,
                        accent = accent)
                    Spacer(Modifier.height(10.dp))
                    PlaybackControls(state, isLoading, onToggle, onNext, onPrev,
                        onShuffle, onRepeat, accent = accent)
                    Spacer(Modifier.height(26.dp))
                }
            }
        }
    }
    if (shareDialog) ShareStyleDialog(track, badge, positionMs,
        state.durationMs) { shareDialog = false }
    if (playlistDialog) PlaylistDialog(track.id, track) { playlistDialog = false }
    if (detailDialog) {
        val f = state.format
        TuneAlertDialog(
            onDismissRequest = { detailDialog = false },
            title = { Text("Detail audio", color = TextHi) },
            text = {
                Column {
                    if (f == null) Text("Format belum diketahui.", color = TextLo)
                    else {
                        DetailRow("Codec", f.codecLabel)
                        DetailRow("Bitrate", "${f.bitrateBps / 1000} kbps")
                        DetailRow("Sample rate",
                            if (f.sampleRateHz > 0) "${f.sampleRateHz} Hz"
                            else "Tidak dilaporkan server")
                        DetailRow("Kanal",
                            if (f.channels > 0) "${f.channels}" else "-")
                        DetailRow("Sumber", "${f.clientName} itag ${f.itag}")
                        Spacer(Modifier.height(8.dp))
                        Text("Mode Pure: tanpa EQ/efek, sinyal apa adanya. " +
                            "Badge selalu format nyata yang diputar.",
                            color = TextLo, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detailDialog = false }) {
                Text("Mengerti", color = Accent) } },
        )
    }
    if (sleepDialog) {
        TuneAlertDialog(
            onDismissRequest = { sleepDialog = false },
            title = { Text("Timer tidur", color = TextHi) },
            text = {
                Column {
                    listOf(0 to "Mati", 15 to "15 menit", 30 to "30 menit",
                        60 to "60 menit", -1 to "Akhir lagu ini")
                        .forEach { (mins, label) ->
                            val active = when (mins) {
                                0 -> state.sleepEndsAtMs == 0L &&
                                    !state.sleepAtTrackEnd
                                -1 -> state.sleepAtTrackEnd
                                else -> state.sleepEndsAtMs > 0
                            }
                            MenuRow(
                                if (active) Icons.Filled.CheckCircle
                                else Icons.Filled.Bedtime, label) {
                                onSleepTimer(mins); sleepDialog = false }
                        }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { sleepDialog = false }) {
                Text("Tutup", color = TextLo) } },
        )
    }
    if (menuDialog) {
        TuneAlertDialog(
            onDismissRequest = { menuDialog = false },
            title = { Text(track.title, color = TextHi, maxLines = 1,
                overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    MenuRow(if (isFav) Icons.Filled.Favorite
                        else Icons.Filled.FavoriteBorder,
                        if (isFav) "Hapus dari favorit" else "Tambah favorit") {
                        LibraryStore.toggleFavorite(track); favTick++
                        menuDialog = false }
                    MenuRow(Icons.Filled.PlaylistAdd, "Tambah ke playlist") {
                        menuDialog = false; playlistDialog = true }
                    MenuRow(Icons.Filled.Share, "Bagikan kartu lagu") {
                        menuDialog = false; shareDialog = true }
                    MenuRow(if (isDownloaded) Icons.Filled.DownloadDone
                        else Icons.Filled.Download,
                        if (isDownloaded) "Sudah diunduh" else "Unduh") {
                        if (!isDownloaded) onDownload(); menuDialog = false }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { menuDialog = false }) {
                Text("Tutup", color = TextLo) } },
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, color = TextLo, modifier = Modifier.weight(1f))
        Text(value, color = TextHi, fontWeight = FontWeight.SemiBold)
    }
}

/** Seekbar waveform 1.1.0: batang deterministik dari id lagu,
 *  bagian terputar emas, ketuk/geser untuk lompat. */
@Composable
private fun WaveformSeek(trackId: String, positionMs: Long,
                         durationMs: Long, onSeek: (Long) -> Unit,
                         accent: Color = Accent) {
    val dur = durationMs.coerceAtLeast(1)
    var scrub by remember(trackId) { mutableStateOf<Float?>(null) }
    val progress = scrub ?: (positionMs.toFloat() / dur).coerceIn(0f, 1f)
    val bars = remember(trackId) {
        val rnd = kotlin.random.Random(trackId.hashCode())
        List(56) { 0.25f + rnd.nextFloat() * 0.75f }
    }
    val inactive = TextLo.copy(alpha = 0.35f)
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxWidth().height(44.dp)
            .pointerInput(trackId, dur) {
                detectTapGestures { offset ->
                    onSeek((offset.x / size.width * dur).toLong()
                        .coerceIn(0, dur))
                }
            }
            .pointerInput(trackId, dur) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        scrub?.let { onSeek((it * dur).toLong()) }; scrub = null
                    },
                    onDragCancel = { scrub = null },
                ) { change, _ ->
                    change.consume()
                    scrub = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }) {
        val barW = size.width / bars.size
        bars.forEachIndexed { i, h ->
            val x = i * barW + barW * 0.22f
            val bh = size.height * h
            drawRoundRect(
                color = if ((i + 0.5f) / bars.size <= progress) accent
                    else inactive,
                topLeft = Offset(x, (size.height - bh) / 2f),
                size = androidx.compose.ui.geometry.Size(barW * 0.56f, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                    barW * 0.28f, barW * 0.28f))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(fmtTime(scrub?.let { (it * dur).toLong() } ?: positionMs),
            color = TextLo, fontSize = 12.sp)
        Text(fmtTime(durationMs), color = TextLo, fontSize = 12.sp)
    }
}

/** Mode dengar fokus: gelap total, cover menyatu + lirik berjalan. */
@Composable
private fun FocusModeScreen(
    state: PlayerUiState,
    positionFlow: StateFlow<Long>,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onClose: () -> Unit,
) {
    val track = state.current ?: return
    val positionMs by positionFlow.collectAsState()
    var lyrics by remember(track.id) { mutableStateOf<LyricsResult?>(null) }
    LaunchedEffect(track.id) { lyrics = Lyrics.fetch(track) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val bmp = rememberArtwork(track.artworkUrl, targetPx = 1080)
        bmp?.let {
            Image(it.asImageBitmap(), null,
                Modifier.fillMaxWidth().fillMaxHeight(0.55f),
                contentScale = ContentScale.Crop, alpha = 0.85f)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Transparent, Color.Black.copy(alpha = 0.35f), Color.Black))))
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("MODE FOKUS", color = GoldBadge, fontSize = 12.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, "Keluar mode fokus",
                        tint = Color.White)
                }
            }
            Spacer(Modifier.weight(1f))
            val lines = lyrics?.takeIf { it.synced }?.lines.orEmpty()
            val active = lines.indexOfLast { it.timeMs <= positionMs }
            if (lines.isNotEmpty() && active >= 0) {
                Text(lines[active].text, color = Color.White, fontSize = 30.sp,
                    lineHeight = 38.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
                lines.getOrNull(active + 1)?.let { next ->
                    Spacer(Modifier.height(12.dp))
                    Text(next.text, color = Color.White.copy(alpha = 0.45f),
                        fontSize = 19.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth())
                }
            } else {
                Text(track.title, color = Color.White, fontSize = 30.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(track.artist, color = Color.White.copy(alpha = 0.65f),
                    fontSize = 17.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(28.dp))
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPrev, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipPrevious, "Sebelumnya",
                        tint = Color.White, modifier = Modifier.size(36.dp))
                }
                Spacer(Modifier.width(18.dp))
                Box(Modifier.size(68.dp).clip(CircleShape)
                    .background(Color.White).clickable { onToggle() },
                    contentAlignment = Alignment.Center) {
                    Icon(if (state.isPlaying) Icons.Filled.Pause
                        else Icons.Filled.PlayArrow,
                        if (state.isPlaying) "Jeda" else "Putar",
                        tint = Color.Black, modifier = Modifier.size(38.dp))
                }
                Spacer(Modifier.width(18.dp))
                IconButton(onClick = onNext, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipNext, "Berikutnya",
                        tint = Color.White, modifier = Modifier.size(36.dp))
                }
            }
            Spacer(Modifier.height(36.dp))
        }
    }
}

@Composable
private fun ActionItem(icon: androidx.compose.ui.graphics.vector.ImageVector,
                       label: String, tint: Color, loading: Boolean = false,
                       onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }.padding(6.dp)) {
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), color = Accent)
        else Icon(icon, label, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = TextLo, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit,
                    accent: Color = Accent) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    val dur = durationMs.coerceAtLeast(1)
    Slider(
        value = scrub ?: (positionMs.toFloat() / dur).coerceIn(0f, 1f),
        onValueChange = { scrub = it },
        onValueChangeFinished = {
            scrub?.let { onSeek((it * dur).toLong()) }; scrub = null
        },
        colors = SliderDefaults.colors(
            thumbColor = accent, activeTrackColor = accent,
            inactiveTrackColor = TextLo.copy(alpha = 0.30f)),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(fmtTime(scrub?.let { (it * dur).toLong() } ?: positionMs),
            color = TextLo, fontSize = 12.sp)
        Text(fmtTime(durationMs), color = TextLo, fontSize = 12.sp)
    }
}

@Composable
private fun PlaybackControls(state: PlayerUiState, isLoading: Boolean,
                             onToggle: () -> Unit, onNext: () -> Unit,
                             onPrev: () -> Unit, onShuffle: () -> Unit,
                             onRepeat: () -> Unit, accent: Color = Accent) {
    val haptic = LocalHapticFeedback.current
    // Ikon di atas aksen: gelap bila aksen terang, putih bila gelap.
    val onAccent = if (accent.luminance() > 0.45f) Color(0xFF14100A)
        else Color.White
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()) {
        ToggleBtn(Icons.Filled.Shuffle, "Acak", state.shuffle, onShuffle, accent)
        IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onPrev() }, modifier = Modifier.size(52.dp)) {
            Icon(Icons.Filled.SkipPrevious, "Sebelumnya", tint = TextHi,
                modifier = Modifier.size(38.dp))
        }
        Box(Modifier.size(72.dp).shadow(16.dp, CircleShape)
            .clip(CircleShape)
            .background(accent)
            .clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onToggle() }, contentAlignment = Alignment.Center) {
            if (isLoading) CircularProgressIndicator(color = onAccent)
            else AnimatedContent(targetState = state.isPlaying, label = "playMorph",
                transitionSpec = { fadeIn() togetherWith fadeOut() }) { playing ->
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (playing) "Jeda" else "Putar",
                    tint = onAccent,
                    modifier = Modifier.size(44.dp)
                        .offset(x = if (playing) 0.dp else 3.dp))
            }
        }
        IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onNext() }, modifier = Modifier.size(52.dp)) {
            Icon(Icons.Filled.SkipNext, "Berikutnya", tint = TextHi,
                modifier = Modifier.size(38.dp))
        }
        ToggleBtn(
            if (state.repeat == RepeatMode.ONE) Icons.Filled.RepeatOne
            else Icons.Filled.Repeat,
            "Ulangi", state.repeat != RepeatMode.OFF, onRepeat, accent)
    }
}

@Composable
private fun ToggleBtn(icon: androidx.compose.ui.graphics.vector.ImageVector,
                      label: String, active: Boolean, onClick: () -> Unit,
                      accent: Color = Accent) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick) {
            Icon(icon, label, tint = if (active) accent else TextLo,
                modifier = Modifier.size(24.dp))
        }
        Box(Modifier.size(5.dp).clip(CircleShape)
            .background(if (active) accent else Color.Transparent))
    }
}

@Composable
private fun PlaylistDialog(trackId: String, track: id.tunebox.data.Track,
                           onDismiss: () -> Unit) {
    var refresh by remember { mutableStateOf(0) }
    val playlists = remember(refresh) { LibraryStore.playlists() }
    var newName by remember { mutableStateOf("") }
    TuneAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah ke playlist", color = TextHi) },
        text = {
            Column {
                playlists.forEach { pl ->
                    Row(Modifier.fillMaxWidth().clickable {
                        LibraryStore.addToPlaylist(pl.name, track)
                        onDismiss()
                    }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.QueueMusic, null, tint = Accent)
                        Spacer(Modifier.width(10.dp))
                        Text(pl.name, color = TextHi)
                        Spacer(Modifier.weight(1f))
                        Text("${pl.tracks.size} lagu", color = TextLo)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("Playlist baru") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        if (newName.isNotBlank()) {
                            LibraryStore.createPlaylist(newName.trim())
                            LibraryStore.addToPlaylist(newName.trim(), track)
                            onDismiss()
                        }
                    }) { Icon(Icons.Filled.Add, "Buat & tambah", tint = Accent) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Tutup") } },
    )
}

/**
 * Layar LIRIK PENUH (permintaan boss 18 Des): bukan menukar cover.
 * Latar glow/blur warna cover sesuai tema, judul+artis kecil di atas,
 * lirik sinkron besar di tengah, ketuk baris = lompat ke detik itu,
 * kontrol minimal di bawah.
 */
@Composable
fun LyricsScreen(
    state: PlayerUiState,
    positionFlow: StateFlow<Long>,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onSeek: (Long) -> Unit,
    onClose: () -> Unit,
    seedLyrics: LyricsResult? = null,
) {
    val track = state.current ?: return
    val positionMs by positionFlow.collectAsState()
    val accent = rememberCoverAccent(track.artworkUrl)
    var lyrics by remember(track.id) { mutableStateOf(seedLyrics) }
    var loaded by remember(track.id) { mutableStateOf(seedLyrics != null) }
    LaunchedEffect(track.id) {
        if (seedLyrics == null) {
            lyrics = Lyrics.fetch(track)
            loaded = true
        }
    }
    SwipeBackBox(onBack = onClose) {
        Box(Modifier.fillMaxSize()) {
            PlayerBackground(track.artworkUrl)
            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.KeyboardArrowDown, "Kembali ke player",
                            tint = TextHi, modifier = Modifier.size(32.dp))
                    }
                    Artwork(track.artworkUrl, 44, radius = 8)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track.title, color = TextHi, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, color = TextLo, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("LIRIK", color = Accent, fontSize = 12.sp,
                        fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(18.dp))
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        !loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = Accent)
                                Spacer(Modifier.height(12.dp))
                                Text("Mencari lirik…", color = TextLo)
                            }
                        }
                        lyrics == null || lyrics!!.lines.isEmpty() ->
                            Box(Modifier.fillMaxSize(), Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(24.dp)) {
                                    Icon(Icons.Filled.Lyrics, null, tint = TextLo,
                                        modifier = Modifier.size(48.dp))
                                    Spacer(Modifier.height(14.dp))
                                    Text("Lirik lagu ini belum ketemu",
                                        color = TextHi, fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp, textAlign = TextAlign.Center)
                                    Spacer(Modifier.height(6.dp))
                                    Text("Basis data lirik terbuka belum punya " +
                                        "\"${track.title}\" dari ${track.artist}. " +
                                        "Lagunya tetap bisa dinikmati kok.",
                                        color = TextLo, textAlign = TextAlign.Center)
                                }
                            }
                        else -> {
                            val result = lyrics!!
                            val lines = result.lines
                            val active = if (result.synced)
                                lines.indexOfLast { it.timeMs <= positionMs } else -1
                            val listState = rememberLazyListState()
                            LaunchedEffect(active) {
                                if (active >= 0) listState.animateScrollToItem(
                                    (active - 2).coerceAtLeast(0))
                            }
                            LazyColumn(state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 80.dp),
                                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                                itemsIndexed(lines) { i, line ->
                                    val lineColor by animateColorAsState(when {
                                            i == active -> TextHi
                                            result.synced && i < active ->
                                                TextLo.copy(alpha = 0.45f)
                                            else -> TextLo.copy(alpha = 0.80f)
                                        }, label = "lyricColor")
                                    val lineScale by animateFloatAsState(
                                        if (i == active) 1f else 0.92f,
                                        spring(dampingRatio = 0.8f),
                                        label = "lyricScale")
                                    Column(Modifier.fillMaxWidth()
                                        .scale(lineScale)
                                        .clickable(enabled = result.synced) {
                                            onSeek(line.timeMs)
                                        }
                                        .padding(vertical = 2.dp)) {
                                        Text(
                                            line.text,
                                            color = if (i == active) GoldBadge
                                                else lineColor,
                                            fontSize = if (i == active) 27.sp else 24.sp,
                                            lineHeight = if (i == active) 34.sp else 31.sp,
                                            fontWeight = if (i == active)
                                                FontWeight.Bold
                                                else FontWeight.SemiBold,
                                        )
                                        // Karaoke: progres emas di dalam
                                        // baris aktif menuju baris berikut.
                                        if (i == active && result.synced) {
                                            val nextMs = lines.getOrNull(i + 1)
                                                ?.timeMs ?: (line.timeMs + 4000)
                                            val frac = ((positionMs - line.timeMs)
                                                .toFloat() /
                                                (nextMs - line.timeMs)
                                                    .coerceAtLeast(1))
                                                .coerceIn(0f, 1f)
                                            Spacer(Modifier.height(6.dp))
                                            Box(Modifier.fillMaxWidth(0.42f)
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(TextLo
                                                    .copy(alpha = 0.30f))) {
                                                Box(Modifier.fillMaxWidth(frac)
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(50))
                                                    .background(GoldBadge))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                SeekBar(positionMs, state.durationMs, onSeek, accent = accent)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPrev, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.SkipPrevious, "Sebelumnya", tint = TextHi,
                            modifier = Modifier.size(36.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    Box(Modifier.size(68.dp).shadow(14.dp, CircleShape)
                        .clip(CircleShape)
                        .background(accent)
                        .clickable { onToggle() }, contentAlignment = Alignment.Center) {
                        Icon(
                            if (state.isPlaying) Icons.Filled.Pause
                            else Icons.Filled.PlayArrow,
                            if (state.isPlaying) "Jeda" else "Putar",
                            tint = if (accent.luminance() > 0.45f)
                                Color(0xFF14100A) else Color.White,
                            modifier = Modifier.size(38.dp)
                                .offset(x = if (state.isPlaying) 0.dp else 2.dp))
                    }
                    Spacer(Modifier.width(18.dp))
                    IconButton(onClick = onNext, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.SkipNext, "Berikutnya", tint = TextHi,
                            modifier = Modifier.size(36.dp))
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}

@Composable
fun QueueScreen(state: PlayerUiState, onPlay: (Int) -> Unit, onBack: () -> Unit,
                onArtist: (String) -> Unit,
                onAutoplay: (Boolean) -> Unit = {},
                onMove: (Int, Int) -> Unit = { _, _ -> },
                onRemove: (Int) -> Unit = {},
                onBlockTrack: (id.tunebox.data.Track) -> Unit = {},
                onBlockArtist: (id.tunebox.data.Track) -> Unit = {},
                onSavePlaylist: (String) -> Unit = {}) {
    var saveDialog by remember { mutableStateOf(false) }
    SwipeBackBox(onBack = onBack) {
        Column(Modifier.fillMaxSize().background(Bg)) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, "Kembali", tint = TextHi)
                }
                Column(Modifier.weight(1f)) {
                    Text("Antrian putar", fontSize = 20.sp, fontFamily = TitleFont,
                        fontWeight = FontWeight.Bold, color = TextHi)
                    if (state.contextLabel.isNotEmpty())
                        Text("dari ${state.contextLabel}", color = TextLo,
                            style = MaterialTheme.typography.bodySmall)
                }
                if (state.queue.isNotEmpty()) IconButton(
                    onClick = { saveDialog = true }) {
                    Icon(Icons.Filled.PlaylistAdd,
                        "Simpan antrean jadi playlist", tint = TextHi)
                }
            }
            // Autoplay radio jelas di atas antrean.
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Radio, null, tint = Accent,
                    modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Autoplay radio", fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold, color = TextHi)
                    Text("Antrean habis, lanjut lagu yang relevan",
                        fontSize = 13.sp, color = TextLo)
                }
                Switch(checked = state.autoplay, onCheckedChange = onAutoplay,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Accent,
                        checkedThumbColor = Color.White,
                        checkedBorderColor = Accent,
                        uncheckedTrackColor = Surface2,
                        uncheckedThumbColor = TextLo,
                        uncheckedBorderColor = Outline))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(state.queue) { i, track ->
                    var menuOpen by remember(track.id, i) { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            TrackRow(track, highlighted = i == state.index,
                                onArtist = onArtist) { onPlay(i) }
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert,
                                    "Menu ${track.title}", tint = TextLo)
                            }
                            DropdownMenu(expanded = menuOpen,
                                onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Naik") },
                                    leadingIcon = { Icon(
                                        Icons.Filled.KeyboardArrowUp, null) },
                                    enabled = i > 0,
                                    onClick = { menuOpen = false
                                        onMove(i, i - 1) })
                                DropdownMenuItem(
                                    text = { Text("Turun") },
                                    leadingIcon = { Icon(
                                        Icons.Filled.KeyboardArrowDown, null) },
                                    enabled = i < state.queue.lastIndex,
                                    onClick = { menuOpen = false
                                        onMove(i, i + 1) })
                                DropdownMenuItem(
                                    text = { Text("Hapus dari antrean") },
                                    leadingIcon = { Icon(
                                        Icons.Filled.Delete, null) },
                                    enabled = i != state.index,
                                    onClick = { menuOpen = false
                                        onRemove(i) })
                                DropdownMenuItem(
                                    text = { Text("Blokir lagu ini") },
                                    leadingIcon = { Icon(
                                        Icons.Filled.Block, null) },
                                    onClick = { menuOpen = false
                                        onBlockTrack(track) })
                                DropdownMenuItem(
                                    text = { Text("Blokir artis ini") },
                                    leadingIcon = { Icon(
                                        Icons.Filled.PersonOff, null) },
                                    onClick = { menuOpen = false
                                        onBlockArtist(track) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (saveDialog) {
        var name by remember { mutableStateOf(
            state.contextLabel.ifBlank { "Antrean Tunebox" }) }
        TuneAlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text("Simpan antrean jadi playlist", color = TextHi) },
            text = {
                Column {
                    Text("${state.queue.size} lagu akan disimpan sebagai " +
                        "playlist baru.", color = TextLo)
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it },
                        placeholder = { Text("Nama playlist") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        onSavePlaylist(name.trim()); saveDialog = false }
                }) { Text("Simpan", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { saveDialog = false }) {
                Text("Batal", color = TextLo) } },
        )
    }
}


@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector,
                    label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onClick() }
        .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, label, tint = Accent)
        Spacer(Modifier.width(14.dp))
        Text(label, color = TextHi, fontSize = 16.sp)
    }
}
