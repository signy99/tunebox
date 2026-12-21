package id.tunebox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.tunebox.R
import id.tunebox.data.CrashLog
import id.tunebox.data.*
import id.tunebox.player.PlaybackService
import id.tunebox.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Beranda", Icons.Filled.Home),
    SEARCH("Cari", Icons.Filled.Search),
    LIBRARY("Koleksi", Icons.Filled.LibraryMusic),
    SETTINGS("Pengaturan", Icons.Filled.Settings),
}


sealed interface Screen {
    data object Tabs : Screen
    data class Artist(val id: String) : Screen
    data class Collection(val entity: Entity) : Screen
    data class Genre(val name: String, val query: String) : Screen
    data object Queue : Screen
    data object Player : Screen
    data object Lyrics : Screen
}

/** Sinyal klik Dynamic Island/notifikasi: MainActivity menaikkan ini,
 *  TuneboxApp membuka Now Playing. */
var openPlayerSignal by mutableStateOf(0)
private var splashShown = false

@Composable
fun TuneboxApp(controller: PlayerController) {
    var tab by remember { mutableStateOf(Tab.HOME) }
    var stack by remember { mutableStateOf<List<Screen>>(listOf(Screen.Tabs)) }
    val state by controller.state.collectAsState()
    val screen = stack.last()
    fun push(s: Screen) { stack = stack + s }
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    val nav = remember(controller) {
        object : DetailNav {
            override fun openArtist(id: String) = push(Screen.Artist(id))
            override fun openCollection(entity: Entity) = push(Screen.Collection(entity))
            override fun openGenre(name: String, query: String) =
                push(Screen.Genre(name, query))
            override fun playQueue(tracks: List<Track>, index: Int, context: String,
                                   shuffle: Boolean, resumeMs: Long) =
                controller.playQueue(tracks, index, context, shuffle, resumeMs)
            override fun back() = back()
        }
    }
    BackHandler(enabled = stack.size > 1) { back() }
    var showSplash by remember { mutableStateOf(!splashShown) }
    LaunchedEffect(showSplash) {
        if (showSplash) { delay(1250); splashShown = true; showSplash = false }
    }
    LaunchedEffect(openPlayerSignal) {
        if (openPlayerSignal > 0 && state.current != null &&
            screen !is Screen.Player && screen !is Screen.Lyrics) push(Screen.Player)
    }
    LaunchedEffect(tab) { CrashLog.breadcrumb("tab ${tab.label}") }
    // Layout tablet dua panel (1.1.0): lebar >=840dp panel player kanan.
    val isTablet = androidx.compose.ui.platform.LocalConfiguration.current
        .screenWidthDp >= 840
    var panelHidden by remember { mutableStateOf(false) }
    LaunchedEffect(state.current?.id) { panelHidden = false }
    // 1.0.7: pemberitahuan halus versi baru (cek sekali saat buka app).
    var updateNotice by remember {
        mutableStateOf<id.tunebox.data.Updater.UpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        val info = id.tunebox.data.Updater.check()
        if (info != null && info.isNewer) updateNotice = info
    }

    AppBackground(state.current?.artworkUrl) {
        if (showSplash) {
            SplashScreen()
        } else {
            val snackbarHostState = remember { SnackbarHostState() }
            LaunchedEffect(state.notice) {
                state.notice?.let {
                    snackbarHostState.showSnackbar(it)
                    controller.clearNotice()
                }
            }
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                containerColor = Color.Transparent,
                bottomBar = {
                    Column {
                        val cur = state.current
                        if (cur != null && !isTablet &&
                            screen !is Screen.Player &&
                            screen !is Screen.Lyrics) {
                            MiniPlayer(cur,
                                badge = if (Prefs.showBadge) state.format?.badge else null,
                                isPlaying = state.isPlaying,
                                isLoading = state.isLoading,
                                waitingForNetwork = state.waitingForNetwork,
                                positionFlow = controller.positionMs,
                                durationMs = state.durationMs,
                                onToggle = { controller.toggle() },
                                onNext = { controller.next() },
                                onPrev = { controller.previous() },
                                direction = state.direction,
                                onOpen = { push(Screen.Player) })
                        }
                        if (screen is Screen.Tabs) {
                            NavigationBar(containerColor = Color.Transparent,
                                tonalElevation = 0.dp) {
                                Tab.entries.forEach { t ->
                                    NavigationBarItem(
                                        selected = tab == t,
                                        onClick = { tab = t },
                                        icon = { Icon(t.icon, t.label) },
                                        label = { Text(t.label, fontSize = 11.sp) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = Accent,
                                            selectedTextColor = Accent,
                                            unselectedIconColor = TextLo,
                                            unselectedTextColor = TextLo,
                                            indicatorColor = Accent.copy(alpha = 0.16f)))
                                }
                            }
                        }
                    }
                },
            ) { pad ->
                Row(Modifier.fillMaxSize().padding(pad)) {
                Box(Modifier.weight(1.15f).fillMaxHeight()) {
                    AnimatedContent(targetState = screen,
                        transitionSpec = {
                            // 1.0.4: lirik naik dari bawah, antrean dari
                            // kanan, player membesar, sisanya fade-slide.
                            when (targetState) {
                                is Screen.Lyrics ->
                                    (slideInVertically { it } + fadeIn()) togetherWith
                                        (slideOutVertically { it } + fadeOut())
                                is Screen.Queue ->
                                    (slideInHorizontally { it } + fadeIn()) togetherWith
                                        (slideOutHorizontally { it } + fadeOut())
                                is Screen.Player ->
                                    (slideInVertically { it / 3 } + fadeIn() +
                                        scaleIn(initialScale = 0.96f)) togetherWith fadeOut()
                                else ->
                                    (fadeIn() + slideInHorizontally { it / 8 }) togetherWith
                                        fadeOut()
                            }
                        }, label = "screen") { scr ->
                        when (scr) {
                            is Screen.Tabs -> AnimatedContent(targetState = tab,
                                transitionSpec = {
                                    (fadeIn() + slideInHorizontally { it / 10 }) togetherWith
                                        fadeOut()
                                }, label = "tab") { t ->
                                when (t) {
                                    Tab.HOME -> HomeScreen(nav,
                                        onSearch = { tab = Tab.SEARCH })
                                    Tab.SEARCH -> SearchScreen(nav)
                                    Tab.LIBRARY -> LibraryScreen(state, nav,
                                        onPlay = { controller.playIndex(it) })
                                    Tab.SETTINGS -> SettingsScreen(controller)
                                }
                            }
                            is Screen.Artist -> ArtistScreen(scr.id, nav, state.current?.id)
                            is Screen.Collection -> CollectionScreen(scr.entity, nav,
                                state.current?.id)
                            is Screen.Genre -> GenreScreen(scr.name, scr.query, nav,
                                state.current?.id)
                            is Screen.Queue -> QueueScreen(state,
                                onPlay = { controller.playIndex(it) },
                                onBack = { back() },
                                onArtist = { push(Screen.Artist(it)) },
                                onAutoplay = { controller.setAutoplay(it) },
                                onMove = { from, to ->
                                    controller.moveQueueItem(from, to) },
                                onRemove = { controller.removeQueueItem(it) },
                                onBlockTrack = { controller.blockTrack(it) },
                                onBlockArtist = { controller.blockArtistOf(it) },
                                onSavePlaylist = {
                                    controller.saveQueueAsPlaylist(it) })
                            is Screen.Player -> PlayerScreen(state,
                                controller.positionMs,
                                badge = if (Prefs.showBadge) state.format?.badge else null,
                                onToggle = { controller.toggle() },
                                onNext = { controller.next() },
                                onPrev = { controller.previous() },
                                onSeek = { controller.seekTo(it) },
                                onShuffle = { controller.toggleShuffle() },
                                onRepeat = { controller.cycleRepeat() },
                                onArtist = { push(Screen.Artist(it)) },
                                onQueue = { push(Screen.Queue) },
                                onLyrics = { push(Screen.Lyrics) },
                                onClose = { back() },
                                onDownload = { state.current?.let { controller.download(it) } },
                                onSleepTimer = { controller.setSleepTimer(it) })
                            is Screen.Lyrics -> LyricsScreen(state,
                                controller.positionMs,
                                onToggle = { controller.toggle() },
                                onNext = { controller.next() },
                                onPrev = { controller.previous() },
                                onSeek = { controller.seekTo(it) },
                                onClose = { back() })
                        }
                    }
                }
                if (isTablet && state.current != null && !panelHidden &&
                    screen !is Screen.Player && screen !is Screen.Lyrics) {
                    Box(Modifier.weight(0.85f).fillMaxHeight()) {
                        PlayerScreen(state, controller.positionMs,
                            badge = if (Prefs.showBadge)
                                state.format?.badge else null,
                            onToggle = { controller.toggle() },
                            onNext = { controller.next() },
                            onPrev = { controller.previous() },
                            onSeek = { controller.seekTo(it) },
                            onShuffle = { controller.toggleShuffle() },
                            onRepeat = { controller.cycleRepeat() },
                            onArtist = { push(Screen.Artist(it)) },
                            onQueue = { push(Screen.Queue) },
                            onLyrics = { push(Screen.Lyrics) },
                            onClose = { panelHidden = true },
                            onDownload = { state.current?.let {
                                controller.download(it) } },
                            onSleepTimer = { controller.setSleepTimer(it) })
                    }
                }
                }
            }
        }
    }
    updateNotice?.let { info ->
        // Update wajib (1.1.0): versi di bawah minimum manifest =
        // dialog tidak bisa ditutup sebelum perbarui.
        TuneAlertDialog(
            onDismissRequest = { if (!info.isMandatory) updateNotice = null },
            title = { Text(
                if (info.isMandatory) "Wajib perbarui ke ${info.versionName}"
                else "Versi ${info.versionName} tersedia", color = TextHi) },
            text = { Text(
                (if (info.isMandatory)
                    "Versi Tunebox ini sudah tidak didukung. Perbarui dulu " +
                    "untuk lanjut mendengarkan.\n\n" else "") +
                info.notes.ifBlank { "Ada versi Tunebox yang lebih baru." },
                color = TextLo) },
            confirmButton = {
                TextButton(onClick = {
                    if (!info.isMandatory) updateNotice = null
                    stack = listOf(Screen.Tabs)
                    tab = Tab.SETTINGS
                }) { Text("Perbarui sekarang", color = Accent) }
            },
            dismissButton = {
                if (!info.isMandatory) TextButton(
                    onClick = { updateNotice = null }) {
                    Text("Nanti", color = TextLo) }
            })
    }
    // Panduan izin baterai di awal (sekali tampil).
    var batteryGuide by remember {
        mutableStateOf(!Prefs.batteryGuideShown) }
    if (batteryGuide && !showSplash) {
        val guideContext = androidx.compose.ui.platform.LocalContext.current
        TuneAlertDialog(
            onDismissRequest = {
                Prefs.batteryGuideShown = true; batteryGuide = false },
            title = { Text("Biar lagu tidak berhenti di latar", color = TextHi) },
            text = { Text(
                "Beberapa HP (terutama HyperOS) membunuh aplikasi musik " +
                "saat layar mati. Agar Tunebox lanjut memutar:\n\n" +
                "1. Kunci Tunebox di recent apps (tekan lama kartu " +
                "aplikasi, pilih kunci/gembok).\n" +
                "2. Set baterai Tunebox ke \"Tidak dibatasi\" lewat " +
                "tombol di bawah.\n\n" +
                "Tanpa login, tanpa akun — Tunebox langsung memutar.",
                color = TextLo) },
            confirmButton = {
                TextButton(onClick = {
                    Prefs.batteryGuideShown = true; batteryGuide = false
                    runCatching { guideContext.startActivity(
                        android.content.Intent(
                            android.provider.Settings
                                .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }) { Text("Pengaturan baterai", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    Prefs.batteryGuideShown = true; batteryGuide = false }) {
                    Text("Nanti", color = TextLo) }
            })
    }
    state.error?.let { err ->
        TuneAlertDialog(onDismissRequest = { controller.clearError() },
            title = { Text("Belum bisa diputar") },
            text = { Text(err) },
            confirmButton = {
                TextButton(onClick = { controller.retry() }) { Text("Coba lagi") }
            },
            dismissButton = {
                TextButton(onClick = { controller.clearError() }) { Text("Tutup") }
            })
    }
}

/** Layar loading awal 1.3.0 — TERKUNCI atas perintah boss
 *  21 Des 2026: logo T + tulisan Tunebox TETAP yang lama, besar,
 *  TANPA teks tambahan. Logo: palang atas dan badan bawah awalnya
 *  TERPISAH lalu tiba-tiba bergabung jadi satu. Tulisan BERGERAK:
 *  huruf masuk satu per satu, bergelombang, sapuan cahaya aksen
 *  melewati huruf — bukan cuma zoom. Background + aksen mengikuti
 *  tema aktif (Elegan/Glass/Minimal). Durasi 1,25 dtk.
 *  Contoh visual: loading-screen-final.gif. */
@Composable
fun SplashScreen() {
    var elapsed by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = System.currentTimeMillis()
        while (true) {
            elapsed = (System.currentTimeMillis() - start).toFloat()
            delay(16)
        }
    }
    val pal = TuneTheme.palette
    val tSec = elapsed / 1000f
    fun seg(from: Float, dur: Float) =
        ((elapsed - from) / dur).coerceIn(0f, 1f)
    fun easeOut(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)
    // Logo: bagian terpisah ditahan, lalu SNAP bergabung 320-620ms
    // (easeIn = makin cepat, terasa "tiba-tiba"), settle overshoot.
    val snapRaw = seg(320f, 300f)
    val snap = snapRaw * snapRaw * (3f - 2f * snapRaw)
    val settle = if (elapsed > 620f)
        kotlin.math.sin((elapsed - 620f) / 90f) *
            kotlin.math.exp(-(elapsed - 620f) / 160f) * 4f else 0f
    val apart = 1f - snap
    val logoAlpha = seg(0f, 220f)
    val floatY = kotlin.math.sin(tSec * 3.3f) * 4f * snap
    val glowPulse = 0.5f + 0.5f * kotlin.math.sin(tSec * 3.3f)
    val joinFlash = if (elapsed in 600f..950f)
        (1f - (elapsed - 600f) / 350f) * 0.22f else 0f
    val glowAlpha = (0.08f + 0.06f * glowPulse) * snap + joinFlash
    val barEase = easeOut(seg(500f, 650f))
    // Background mengikuti tema aktif.
    val bgBrush = when {
        pal.glass -> null // AppBackground: blur cover + gradasi gelap
        pal.dark -> Brush.verticalGradient(
            listOf(Color(0xFF10151B), pal.bg, pal.bg))
        else -> Brush.verticalGradient(listOf(pal.bg, pal.bg))
    }
    Box(Modifier.fillMaxSize()
        .then(if (bgBrush != null) Modifier.background(bgBrush)
              else Modifier),
        contentAlignment = Alignment.Center) {
        // Glow aksen tema berdenyut di belakang logo.
        Box(Modifier.size(360.dp).clip(CircleShape).background(
            Brush.radialGradient(listOf(
                Accent.copy(alpha = glowAlpha.coerceIn(0f, 0.4f)),
                Color.Transparent))))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Logo T: palang + lipatan dari kiri-atas, badan dari
            // kanan-bawah, bergabung jadi satu logo utuh yang lama.
            Canvas(Modifier.size(170.dp)
                .offset(y = (floatY + settle).dp)) {
                val w = size.width; val h = size.height
                fun x(v: Float) = v / 108f * w
                fun y(v: Float) = v / 108f * h
                fun poly(points: List<Pair<Float, Float>>,
                         dx: Float, dy: Float) =
                    androidx.compose.ui.graphics.Path().apply {
                        moveTo(x(points[0].first + dx),
                               y(points[0].second + dy))
                        points.drop(1).forEach {
                            lineTo(x(it.first + dx), y(it.second + dy)) }
                        close()
                    }
                val main = (if (pal.dark) Color.White else Accent)
                    .copy(alpha = logoAlpha)
                val fold = (if (pal.dark) Color(0xFFD9DEE3) else TextHi)
                    .copy(alpha = logoAlpha)
                val topDx = -34f * apart; val topDy = -30f * apart
                val botDx = 34f * apart; val botDy = 34f * apart
                drawPath(poly(listOf(18f to 22f, 90f to 22f,
                    90f to 42f, 18f to 42f), topDx, topDy), main)
                drawPath(poly(listOf(70f to 42f, 90f to 22f,
                    90f to 42f), topDx, topDy), fold)
                drawPath(poly(listOf(64f to 46f, 64f to 74f,
                    49f to 90f, 36f to 90f, 36f to 66f),
                    botDx, botDy), main)
            }
            Spacer(Modifier.height(22.dp))
            // Tulisan Tunebox bergerak: huruf masuk satu per satu,
            // gelombang berjalan per huruf, sapuan cahaya aksen.
            Row {
                "Tunebox".forEachIndexed { i, ch ->
                    val local = seg(520f + i * 70f, 420f)
                    val e = easeOut(local)
                    val wavePhase = tSec * 6.6f - i * 0.62f
                    val waveY = kotlin.math.sin(wavePhase) * 5f * e
                    val rot = kotlin.math.sin(wavePhase) * 3f * e
                    // Sapuan cahaya: posisi menyapu huruf berulang.
                    val sweepCycle = ((elapsed - 900f) % 1700f) / 1700f
                    val sweepPos = sweepCycle * 10f - 1.5f
                    val dist = i - sweepPos
                    val shine = if (elapsed > 900f)
                        kotlin.math.exp(-dist * dist / 0.9f) else 0f
                    Text(ch.toString(), fontSize = 54.sp,
                        fontWeight = FontWeight.Bold,
                        color = lerp(TextHi, Accent,
                            (shine * 0.95f).coerceIn(0f, 1f))
                            .copy(alpha = e),
                        modifier = Modifier
                            .offset(x = (kotlin.math.cos(wavePhase) *
                                1.2f * e).dp,
                                y = ((1f - e) * 30f + waveY).dp)
                            .rotate(rot))
                }
            }
            Spacer(Modifier.height(44.dp))
            // Garis aksen tema tipis memanjang sebagai penanda loading.
            Box(Modifier.width(160.dp).height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(TextHi.copy(alpha = 0.14f * barEase))) {
                Box(Modifier.fillMaxHeight()
                    .fillMaxWidth(barEase.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(Accent))
            }
        }
    }
}

/** Logo T geometri bentuk F (pilihan boss): bilah atas lebar, potongan
 *  diagonal kanan atas, batang miring. Vector bersih standar Adobe. */
@Composable
fun LogoMark(size: Int = 26) {
    val color = if (TuneTheme.palette.dark) Color.White else Accent
    val fold = if (TuneTheme.palette.dark) Color(0xFFD9DEE3) else TextHi
    Canvas(Modifier.size(size.dp)) {
        val w = this.size.width; val h = this.size.height
        fun x(v: Float) = v / 108f * w
        fun y(v: Float) = v / 108f * h
        fun poly(points: List<Pair<Float, Float>>) =
            androidx.compose.ui.graphics.Path().apply {
                moveTo(x(points[0].first), y(points[0].second))
                points.drop(1).forEach { lineTo(x(it.first), y(it.second)) }
                close()
            }
        drawPath(poly(listOf(18f to 22f, 90f to 22f, 90f to 42f, 18f to 42f)), color)
        drawPath(poly(listOf(70f to 42f, 90f to 22f, 90f to 42f)), fold)
        drawPath(poly(listOf(64f to 46f, 64f to 74f, 49f to 90f, 36f to 90f, 36f to 66f)), color)
    }
}

@Composable
fun LogoWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LogoMark(26)
        Spacer(Modifier.width(8.dp))
        Text("Tunebox", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextHi)
    }
}

data class Mood(val name: String, val subtitle: String, val query: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector)

val MOODS = listOf(
    Mood("Galau malam", "Pelan, buat merenung",
        "lagu galau indonesia akustik malam", Icons.Filled.Nightlife),
    Mood("Fokus kerja", "Tenang tanpa ganggu",
        "musik fokus kerja instrumental lofi", Icons.Filled.Work),
    Mood("Semangat pagi", "Naikkan energi",
        "lagu semangat pagi indonesia upbeat", Icons.Filled.WbSunny),
    Mood("Hujan", "Hangat dan santai",
        "lagu akustik santai hujan indonesia", Icons.Filled.Umbrella),
)

@Composable
fun HomeScreen(nav: DetailNav, onSearch: () -> Unit = {}) {
    // Beranda 1.0.4: hero Lanjut dengarkan, kartu suasana, Baru
    // diputar, Karena kamu dengar <artis>, Chart Indonesia,
    // Rekomendasi. Data dimuat BERTAHAP (rekomendasi+artis dulu,
    // chart menyusul) agar Beranda ringan dan memori ramping.
    val genreChips = remember {
        listOf(
            "Semua" to "lagu indonesia populer 2026",
            "Pop" to "lagu pop indonesia populer",
            "Galau" to "lagu galau indonesia",
            "Dangdut" to "dangdut populer",
            "Jazz" to "jazz indonesia santai",
            "Lo-fi" to "lofi chill beats",
        )
    }
    var selectedGenre by remember { mutableStateOf("Semua") }
    var genreTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var baseTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var artistTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var chartTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var moodLoading by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    val history = remember { LibraryStore.history() }
    val lastHeard = history.firstOrNull()
    // Mix harian + putar lagi kemarin: lokal dari LibraryStore,
    // seksi hanya tampil bila tidak kosong (lihat HomeContent).
    val dailyMix = remember {
        runCatching { LibraryStore.dailyMix() }.getOrDefault(emptyList()) }
    val yesterday = remember {
        runCatching { LibraryStore.yesterdayTracks() }.getOrDefault(emptyList()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        // Tahap 1: rekomendasi + karena-kamu-dengar (2 query saja,
        // bukan 4 seperti dulu — lebih ringan).
        val artistQ = lastHeard?.let { "${it.artist} lagu terbaik" }
        if (artistQ != null) {
            artistTracks = runCatching { InnerTube.search(artistQ) }
                .getOrDefault(emptyList())
                .filter { it.id != lastHeard.id }.take(6)
        }
        val merged = mutableListOf<Track>()
        for (q in listOf("lagu indonesia populer 2026", "lagu chill akustik indonesia")) {
            runCatching { InnerTube.search(q) }.getOrDefault(emptyList())
                .forEach { tr -> if (merged.none { it.id == tr.id }) merged += tr }
        }
        // Artis terakhir ikut memperkaya rekomendasi tanpa query ekstra.
        artistTracks.forEach { tr -> if (merged.none { it.id == tr.id }) merged += tr }
        baseTracks = merged
        if (merged.isEmpty()) error = "Rekomendasi belum bisa dimuat."
        loading = false
        // Tahap 2 (malas): chart menyusul setelah Beranda tampil.
        delay(700)
        chartTracks = runCatching {
            InnerTube.search("top chart indonesia hari ini lagu terpopuler")
        }.getOrDefault(emptyList()).take(10)
    }
    LaunchedEffect(selectedGenre) {
        if (selectedGenre == "Semua") { genreTracks = emptyList(); return@LaunchedEffect }
        val q = genreChips.first { it.first == selectedGenre }.second
        genreTracks = runCatching { InnerTube.search(q) }.getOrDefault(emptyList())
    }

    val hour = remember { java.util.Calendar.getInstance()
        .get(java.util.Calendar.HOUR_OF_DAY) }
    val greeting = when (hour) {
        in 4..10 -> "Selamat pagi"
        in 11..14 -> "Selamat siang"
        in 15..17 -> "Selamat sore"
        else -> "Selamat malam"
    }
    val recommendations = if (selectedGenre == "Semua") baseTracks else genreTracks
    val recent = if (history.isNotEmpty()) history else baseTracks.take(8)
    val hero = lastHeard ?: baseTracks.firstOrNull()
    val heroPos = if (hero != null && hero.id == Prefs.lastTrackId)
        Prefs.lastPositionMs else 0L
    HomeContent(greeting, genreChips.map { it.first }, selectedGenre,
        { selectedGenre = it }, recent, recommendations,
        loading && baseTracks.isEmpty(),
        if (baseTracks.isEmpty()) error else null, nav, onSearch,
        hero = hero, heroIsResume = lastHeard != null, heroPositionMs = heroPos,
        artistName = lastHeard?.artist, artistTracks = artistTracks,
        chartTracks = chartTracks, moodLoading = moodLoading,
        dailyMix = dailyMix, yesterdayTracks = yesterday,
        onMood = { mood ->
            if (moodLoading == null) {
                moodLoading = mood.name
                scope.launch {
                    val tracks = runCatching { InnerTube.search(mood.query) }
                        .getOrDefault(emptyList())
                    moodLoading = null
                    if (tracks.isNotEmpty())
                        nav.playQueue(tracks, 0, "Suasana ${mood.name}", false)
                }
            }
        })
}

/** Konten Home murni (tanpa jaringan) — dirender Paparazzi untuk
 *  verifikasi visual. */
@Composable
fun HomeContent(greeting: String, genres: List<String>, selectedGenre: String,
                onGenre: (String) -> Unit, recent: List<Track>,
                recommendations: List<Track>, loading: Boolean,
                error: String?, nav: DetailNav, onSearch: () -> Unit = {},
                hero: Track? = null, heroIsResume: Boolean = false,
                heroPositionMs: Long = 0L, artistName: String? = null,
                artistTracks: List<Track> = emptyList(),
                chartTracks: List<Track> = emptyList(),
                moodLoading: String? = null,
                dailyMix: List<Track> = emptyList(),
                yesterdayTracks: List<Track> = emptyList(),
                onMood: (Mood) -> Unit = {}) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(greeting, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                            color = TextHi)
                        Text("Mau dengar apa hari ini?", color = TextLo,
                            fontSize = 14.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    LogoWordmark()
                }
                Spacer(Modifier.height(18.dp))
                SearchPill(onClick = onSearch)
                Spacer(Modifier.height(16.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(genres) { name ->
                        TuneChip(name, selected = selectedGenre == name) {
                            onGenre(name)
                        }
                    }
                }
            }
        }
        if (hero != null) {
            item { Spacer(Modifier.height(18.dp)) }
            item {
                HeroCard(hero,
                    label = if (heroIsResume) "LANJUT DENGARKAN" else "PILIHAN UNTUKMU",
                    positionMs = if (heroIsResume) heroPositionMs else 0L) {
                    val queue = if (recent.any { it.id == hero.id }) recent
                        else listOf(hero) + recommendations.filter { it.id != hero.id }
                    val idx = queue.indexOfFirst { it.id == hero.id }.coerceAtLeast(0)
                    nav.playQueue(queue, idx,
                        if (heroIsResume) "Lanjut dengarkan" else "Pilihan untukmu",
                        false,
                        resumeMs = if (heroIsResume) heroPositionMs else 0L)
                }
            }
        }
        if (dailyMix.isNotEmpty()) {
            item { SectionHeader("Mix Harianmu", action = "Putar semua",
                onAction = { nav.playQueue(dailyMix, 0, "Mix Harianmu", false) }) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    itemsIndexed(dailyMix.take(12)) { i, track ->
                        RecentCard(track) {
                            nav.playQueue(dailyMix, i, "Mix Harianmu", false)
                        }
                    }
                }
            }
        }
        item { SectionHeader("Suasana hari ini", action = null) }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(MOODS) { mood ->
                    MoodCard(mood.name, mood.subtitle, mood.icon,
                        loading = moodLoading == mood.name) { onMood(mood) }
                }
            }
        }
        if (loading) item { LoadingBox() }
        error?.let { e -> item { ErrorText("Gagal memuat: $e") } }
        if (recent.isNotEmpty()) {
            item { SectionHeader("Baru diputar") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    itemsIndexed(recent.take(10)) { i, track ->
                        RecentCard(track) {
                            nav.playQueue(recent, i, "Baru diputar", false)
                        }
                    }
                }
            }
        }
        if (yesterdayTracks.isNotEmpty()) {
            item { SectionHeader("Putar lagi yang kemarin", action = null) }
            itemsIndexed(yesterdayTracks.take(6)) { i, track ->
                RecommendationRow(track, onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(yesterdayTracks, i,
                        "Putar lagi yang kemarin", false)
                }
            }
        }
        if (artistName != null && artistTracks.isNotEmpty()) {
            item { SectionHeader("Karena kamu dengar $artistName", action = null) }
            itemsIndexed(artistTracks.take(5)) { i, track ->
                RecommendationRow(track, onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(artistTracks, i, "Karena kamu dengar $artistName", false)
                }
            }
        }
        if (chartTracks.isNotEmpty()) {
            item { SectionHeader("Chart Indonesia hari ini", action = null) }
            itemsIndexed(chartTracks.take(10)) { i, track ->
                ChartRow(i + 1, track, onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(chartTracks, i, "Chart Indonesia", false)
                }
            }
        }
        if (recommendations.isNotEmpty()) {
            item {
                SectionHeader(
                    if (selectedGenre == "Semua") "Rekomendasi buat kamu"
                    else "Rekomendasi $selectedGenre")
            }
            itemsIndexed(recommendations.take(20)) { i, track ->
                RecommendationRow(track, onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(recommendations, i,
                        if (selectedGenre == "Semua") "Rekomendasi"
                        else "Genre $selectedGenre", false)
                }
            }
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
}


data class Genre(val name: String, val query: String, val colors: List<Color>,
    val icon: androidx.compose.ui.graphics.vector.ImageVector)

val GENRES = listOf(
    Genre("Pop", "lagu pop indonesia populer", listOf(Color(0xFF8B7CFF), Color(0xFF5B4BD6)), Icons.Filled.Star),
    Genre("Rock", "lagu rock indonesia terbaik", listOf(Color(0xFFFF5C7A), Color(0xFF8E2434)), Icons.Filled.Bolt),
    Genre("Indie", "lagu indie indonesia", listOf(Color(0xFF4DD8C3), Color(0xFF1E7A6B)), Icons.Filled.Spa),
    Genre("Jazz", "jazz indonesia santai", listOf(Color(0xFFFFB84D), Color(0xFF9A5B12)), Icons.Filled.Piano),
    Genre("Dangdut", "dangdut populer", listOf(Color(0xFFFF7AC6), Color(0xFF9A2B6B)), Icons.Filled.GraphicEq),
    Genre("Koplo", "dangdut koplo terbaru", listOf(Color(0xFFFFD24D), Color(0xFFB07A00)), Icons.Filled.Whatshot),
    Genre("Hip-hop", "hip hop indonesia", listOf(Color(0xFF6B7CFF), Color(0xFF2B3A8E)), Icons.Filled.Mic),
    Genre("EDM", "edm dance hits", listOf(Color(0xFF4DC9FF), Color(0xFF14507A)), Icons.Filled.Headphones),
    Genre("Akustik", "lagu akustik indonesia", listOf(Color(0xFFA8E063), Color(0xFF4A7A1E)), Icons.Filled.MusicNote),
    Genre("Religi", "lagu religi islami", listOf(Color(0xFF4DD8A8), Color(0xFF146B4A)), Icons.Filled.Favorite),
    Genre("Anak", "lagu anak indonesia", listOf(Color(0xFFFF9A4D), Color(0xFFB04A12)), Icons.Filled.ChildCare),
    Genre("Lo-fi", "lofi chill beats", listOf(Color(0xFFB48BFF), Color(0xFF5B3A9A)), Icons.Filled.Radio),
    Genre("Metal", "metal indonesia", listOf(Color(0xFF9AA3B2), Color(0xFF3A4048)), Icons.Filled.Album),
    Genre("R&B", "rnb soul hits", listOf(Color(0xFFFF6B9A), Color(0xFF8E2B4A)), Icons.Filled.Audiotrack),
    Genre("K-Pop", "kpop hits terbaru", listOf(Color(0xFF7AE0FF), Color(0xFF3A6BFF)), Icons.Filled.LibraryMusic),
    Genre("Galau", "lagu galau indonesia", listOf(Color(0xFF7A8BFF), Color(0xFF2B2B6B)), Icons.Filled.Nightlife),
)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(nav: DetailNav) {
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var results by remember { mutableStateOf<SearchResults?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var recentSearches by remember { mutableStateOf(Prefs.recentSearches) }

    fun runSearch(q: String) {
        if (q.isBlank()) return
        submitted = q; loading = true; error = null
        if (q.length >= 3) {
            recentSearches = (listOf(q) + recentSearches.filter { it != q }).take(8)
            Prefs.recentSearches = recentSearches
        }
        scope.launch {
            try {
                val r = InnerTube.searchGrouped(q)
                if (submitted == q) {
                    results = r
                    if (r.isEmpty) error = "Tidak ada hasil untuk \"$q\"."
                }
            } catch (e: Exception) {
                if (submitted == q) error = "Pencarian gagal: ${e.message}"
            }
            if (submitted == q) loading = false
        }
    }

    // Pencarian hidup: ketik -> saran + hasil langsung (debounce 350ms).
    LaunchedEffect(query) {
        if (query.isBlank()) {
            suggestions = emptyList(); results = null; submitted = ""; error = null
            return@LaunchedEffect
        }
        delay(200)
        val q = query.trim()
        launch {
            runCatching { InnerTube.suggestions(q) }.getOrDefault(emptyList())
                .let { if (query.trim() == q) suggestions = it }
        }
        delay(200)
        if (query.trim() == q && q.length >= 2) runSearch(q)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(20.dp))
        Text("Cari", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextHi)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text("Cari lagu, artis, atau album…", color = TextLo) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = TextLo) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                    Icon(Icons.Filled.Close, "Hapus", tint = TextLo)
                }
            },
            singleLine = true, shape = RoundedCornerShape(50),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { runSearch(query.trim()) }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = if (TuneTheme.palette.glass)
                    Color.White.copy(alpha = 0.14f) else Surface2,
                unfocusedContainerColor = if (TuneTheme.palette.glass)
                    Color.White.copy(alpha = 0.14f) else Surface2,
                focusedBorderColor = Accent, unfocusedBorderColor = Outline,
                focusedTextColor = TextHi, unfocusedTextColor = TextHi,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (loading) LinearProgressIndicator(
            Modifier.fillMaxWidth().padding(top = 10.dp), color = Accent)
        error?.let { ErrorText(it) }

        when {
            query.isBlank() -> {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (recentSearches.isNotEmpty()) {
                        item {
                            Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("Pencarian terakhir", fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold, color = TextHi,
                                    modifier = Modifier.weight(1f))
                                Text("Hapus", color = Accent, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable {
                                        recentSearches = emptyList()
                                        Prefs.recentSearches = emptyList()
                                    })
                            }
                        }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                recentSearches.forEach { term ->
                                    TuneChip(term, selected = false) {
                                        query = term; runSearch(term)
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Text("Sedang tren", fontSize = 18.sp,
                            fontWeight = FontWeight.Bold, color = TextHi,
                            modifier = Modifier.padding(top = 26.dp, bottom = 12.dp))
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            listOf("lagu viral tiktok indonesia",
                                "top chart indonesia", "lagu galau terbaru",
                                "dangdut koplo viral", "lagu akustik cafe")
                                .forEach { term ->
                                    TuneChip(term, selected = false) {
                                        query = term; runSearch(term)
                                    }
                                }
                        }
                    }
                    item {
                        Text("Jelajahi genre", fontSize = 18.sp,
                            fontWeight = FontWeight.Bold, color = TextHi,
                            modifier = Modifier.padding(top = 26.dp, bottom = 12.dp))
                    }
                    items(GENRES.chunked(2)) { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(bottom = 12.dp)) {
                            pair.forEach { genre ->
                                Box(Modifier.weight(1f).height(74.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (TuneTheme.palette.dark) CardBg
                                        else genre.colors.first().copy(alpha = 0.16f))
                                    .border(1.dp, Outline.copy(alpha = 0.7f),
                                        RoundedCornerShape(16.dp))
                                    .clickable { nav.openGenre(genre.name, genre.query) }
                                    .padding(horizontal = 16.dp),
                                    contentAlignment = Alignment.CenterStart) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(genre.icon, null, tint = Accent,
                                            modifier = Modifier.size(22.dp))
                                        Spacer(Modifier.width(11.dp))
                                        Text(genre.name, color = TextHi, fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                if (suggestions.isNotEmpty() && submitted != query.trim()) {
                    items(suggestions.take(6)) { s ->
                        Row(Modifier.fillMaxWidth().clickable {
                            query = s; runSearch(s)
                        }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Search, null, tint = TextLo,
                                modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(s, color = TextHi)
                        }
                    }
                }
                results?.let { r ->
                    if (r.artists.isNotEmpty()) {
                        item { SectionTitle("Artis / Band") }
                        items(r.artists) { a ->
                            EntityRow(a) { nav.openArtist(a.id) }
                        }
                    }
                    if (r.songs.isNotEmpty()) {
                        item { SectionTitle("Lagu") }
                        itemsIndexed(r.songs) { i, track ->
                            TrackRow(track, onArtist = { nav.openArtist(it) }) {
                                nav.playQueue(r.songs, i, "Pencarian: $submitted", false)
                            }
                        }
                    }
                    if (r.albums.isNotEmpty()) {
                        item { SectionTitle("Album") }
                        item {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                items(r.albums) { a ->
                                    EntityCard(a) { nav.openCollection(a) }
                                }
                            }
                        }
                    }
                    if (r.playlists.isNotEmpty()) {
                        item { SectionTitle("Playlist") }
                        items(r.playlists) { p ->
                            EntityRow(p) { nav.openCollection(p) }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
fun GenreScreen(name: String, query: String, nav: DetailNav, currentTrackId: String?) {
    var results by remember(query) { mutableStateOf<SearchResults?>(null) }
    var error by remember(query) { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        try { results = InnerTube.searchGrouped(query) }
        catch (e: Exception) { error = "Gagal memuat genre: ${e.message}" }
    }
    SwipeBackBox(onBack = { nav.back() }) {
        Box(Modifier.fillMaxSize().background(Bg)) {
            when {
                error != null -> ErrorText(error!!)
                results == null -> LoadingBox()
                else -> {
                    val r = results!!
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            Row(Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { nav.back() }) {
                                    Icon(Icons.Filled.ArrowBack, "Kembali", tint = TextHi)
                                }
                                Column {
                                    Text(name, fontSize = 28.sp,
                                        fontWeight = FontWeight.Bold, color = TextHi)
                                    Text("Genre", color = TextLo,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (r.songs.isNotEmpty()) {
                            item {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    PlayShuffleButtons(
                                        onPlay = { nav.playQueue(r.songs, 0, "Genre $name", false) },
                                        onShuffle = { nav.playQueue(r.songs, 0, "Genre $name", true) },
                                    )
                                }
                            }
                            item { SectionHeader("Lagu $name") }
                            itemsIndexed(r.songs) { i, track ->
                                TrackRow(track, highlighted = track.id == currentTrackId,
                                    onArtist = { nav.openArtist(it) }) {
                                    nav.playQueue(r.songs, i, "Genre $name", false)
                                }
                            }
                        }
                        if (r.artists.isNotEmpty()) {
                            item { SectionTitle("Artis / Band") }
                            item {
                                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(r.artists) { a ->
                                        EntityCard(a) { nav.openArtist(a.id) }
                                    }
                                }
                            }
                        }
                        if (r.playlists.isNotEmpty()) {
                            item { SectionTitle("Playlist") }
                            items(r.playlists) { p ->
                                EntityRow(p) { nav.openCollection(p) }
                            }
                        }
                        if (r.albums.isNotEmpty()) {
                            item { SectionTitle("Album") }
                            item {
                                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(r.albums) { a ->
                                        EntityCard(a) { nav.openCollection(a) }
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(32.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(state: id.tunebox.player.PlayerUiState, nav: DetailNav,
                  onPlay: (Int) -> Unit) {
    var refresh by remember { mutableStateOf(0) }
    val favorites = remember(refresh) { LibraryStore.favorites() }
    val history = remember(refresh) { LibraryStore.history() }
    val downloads = remember(refresh) { LibraryStore.downloads() }
    val playlists = remember(refresh) { LibraryStore.playlists() }
    val mostPlayed = remember(refresh) { LibraryStore.mostPlayed() }
    val weekly = remember(refresh) { LibraryStore.weeklyStats() }
    var newPlaylistName by remember { mutableStateOf<String?>(null) }
    var openPlaylist by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("Semua") }
    var favSort by remember { mutableStateOf("Terbaru") }
    val sortedFavorites = if (favSort == "Judul A-Z")
        favorites.sortedBy { it.title.lowercase() } else favorites
    val showPlaylists = filter == "Semua" || filter == "Playlist"
    val showFavorites = filter == "Semua" || filter == "Favorit"
    val showDownloads = filter == "Semua" || filter == "Unduhan"

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Koleksi", fontSize = 28.sp, fontWeight = FontWeight.Bold,
                        color = TextHi, modifier = Modifier.weight(1f))
                    Box(Modifier.size(42.dp).clip(CircleShape)
                        .background(CardBg)
                        .border(1.dp, Outline.copy(alpha = 0.7f), CircleShape)
                        .clickable { newPlaylistName = "" },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Add, "Buat playlist", tint = TextHi,
                            modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.height(16.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(listOf("Semua", "Playlist", "Favorit", "Unduhan")) { name ->
                        TuneChip(name, selected = filter == name) { filter = name }
                    }
                }
            }
        }
        if (filter == "Semua" && weekly.totalPlays > 0) {
            item { SectionHeader("Statistik minggu ini", action = null) }
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Text("${weekly.totalPlays} lagu diputar 7 hari terakhir",
                        color = TextHi, fontWeight = FontWeight.SemiBold)
                    weekly.topArtists.firstOrNull()?.let { (artist, count) ->
                        Text("Artis teratas: $artist ($count kali)",
                            color = TextLo, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 3.dp))
                    }
                    weekly.topTracks.firstOrNull()?.let { (ev, count) ->
                        Text("Lagu teratas: ${ev.title} ($count kali)",
                            color = TextLo, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
        if (showPlaylists) {
            item { SectionHeader("Playlist") }
            if (mostPlayed.isNotEmpty()) {
                item {
                    LibraryRow(
                        artworkUrl = mostPlayed.first().artworkUrl,
                        mosaicUrls = mostPlayed.map { it.artworkUrl },
                        title = "Sering Diputar",
                        subtitle = "${mostPlayed.size} lagu • playlist pintar",
                        icon = Icons.Filled.TrendingUp,
                        onClick = { nav.playQueue(mostPlayed, 0,
                            "Sering Diputar", false) })
                }
            }
            if (history.isNotEmpty()) {
                item {
                    LibraryRow(
                        artworkUrl = history.first().artworkUrl,
                        mosaicUrls = history.map { it.artworkUrl },
                        title = "Baru Diputar",
                        subtitle = "${history.size} lagu • playlist pintar",
                        icon = Icons.Filled.History,
                        onClick = { nav.playQueue(history, 0,
                            "Baru Diputar", false) })
                }
            }
            if (playlists.isEmpty() && favorites.isEmpty()) {
                item {
                    Text("Belum ada playlist — ketuk + untuk membuat, lalu tambah " +
                        "lagu dari player (ikon playlist).",
                        color = TextLo,
                        modifier = Modifier.padding(horizontal = 20.dp))
                }
            }
            if (favorites.isNotEmpty()) {
                item {
                    LibraryRow(
                        artworkUrl = favorites.first().artworkUrl,
                        mosaicUrls = favorites.map { it.artworkUrl },
                        title = "Favorit", subtitle = "${favorites.size} lagu",
                        icon = Icons.Filled.Favorite,
                        onClick = { nav.playQueue(favorites, 0, "Favorit", false) })
                }
            }
            items(playlists) { pl ->
                Column {
                    LibraryRow(
                        artworkUrl = pl.tracks.firstOrNull()?.artworkUrl,
                        mosaicUrls = pl.tracks.map { it.artworkUrl },
                        title = pl.name, subtitle = "${pl.tracks.size} lagu",
                        icon = Icons.Filled.QueueMusic,
                        onClick = {
                            openPlaylist = if (openPlaylist == pl.name) null else pl.name
                        },
                        trailing = {
                            if (pl.tracks.isNotEmpty()) IconButton(onClick = {
                                nav.playQueue(pl.tracks, 0, pl.name, false)
                            }) { Icon(Icons.Filled.PlayArrow, "Putar playlist",
                                tint = Accent) }
                            IconButton(onClick = {
                                LibraryStore.deletePlaylist(pl.name); refresh++
                            }) { Icon(Icons.Filled.Delete, "Hapus playlist",
                                tint = TextLo, modifier = Modifier.size(20.dp)) }
                        })
                    if (openPlaylist == pl.name) {
                        pl.tracks.forEachIndexed { i, track ->
                            TrackRow(track, number = i + 1,
                                highlighted = track.id == state.current?.id,
                                onArtist = { nav.openArtist(it) }) {
                                nav.playQueue(pl.tracks, i, pl.name, false)
                            }
                        }
                    }
                }
            }
        }
        if (showFavorites && favorites.isNotEmpty()) {
            item { SectionHeader("Lagu favorit", action = null) }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(listOf("Terbaru", "Judul A-Z")) { name ->
                        TuneChip(name, selected = favSort == name) { favSort = name }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            itemsIndexed(sortedFavorites) { i, track ->
                RecommendationRow(track,
                    highlighted = track.id == state.current?.id,
                    onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(sortedFavorites, i, "Favorit", false)
                }
            }
        }
        if (filter == "Semua" && history.isNotEmpty()) {
            item { SectionHeader("Baru diputar") }
            itemsIndexed(history.take(15)) { i, track ->
                RecommendationRow(track,
                    highlighted = track.id == state.current?.id,
                    onArtist = { nav.openArtist(it) }) {
                    nav.playQueue(history, i, "Riwayat", false)
                }
            }
        }
        if (showDownloads && downloads.isNotEmpty()) {
            item { SectionHeader("Unduhan") }
            itemsIndexed(downloads) { i, track ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        RecommendationRow(track,
                            highlighted = track.id == state.current?.id,
                            onArtist = { nav.openArtist(it) }) {
                            nav.playQueue(downloads, i, "Offline", false)
                        }
                    }
                    IconButton(onClick = {
                        LibraryStore.removeDownload(track.id); refresh++
                    }) { Icon(Icons.Filled.Delete, "Hapus unduhan", tint = TextLo) }
                }
            }
        }
        if (filter == "Semua" && state.queue.isNotEmpty()) {
            item {
                SectionHeader(if (state.contextLabel.isNotEmpty())
                    "Antrian dari ${state.contextLabel}" else "Antrian putar")
            }
            itemsIndexed(state.queue) { i, track ->
                TrackRow(track, highlighted = i == state.index,
                    onArtist = { nav.openArtist(it) }) { onPlay(i) }
            }
        }
        if (favorites.isEmpty() && history.isEmpty() && playlists.isEmpty() &&
            downloads.isEmpty() && state.queue.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.LibraryMusic, null, tint = TextLo,
                        modifier = Modifier.size(52.dp))
                    Text("Putar lagu dari Beranda/Cari — riwayat, favorit, " +
                        "playlist, dan unduhan muncul di sini.",
                        color = TextLo, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
        item { Spacer(Modifier.height(28.dp)) }
    }

    newPlaylistName?.let { name ->
        TuneAlertDialog(
            onDismissRequest = { newPlaylistName = null },
            title = { Text("Playlist baru", color = TextHi) },
            text = {
                OutlinedTextField(value = name,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("Nama playlist") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    LibraryStore.createPlaylist(name.trim())
                    newPlaylistName = null; refresh++
                }) { Text("Buat", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { newPlaylistName = null }) {
                    Text("Batal", color = TextLo) }
            },
        )
    }
}

@Composable
fun LibraryRow(artworkUrl: String?, title: String, subtitle: String,
               icon: ImageVector, onClick: () -> Unit,
               mosaicUrls: List<String?> = emptyList(),
               trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clickable { onClick() }
        .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (mosaicUrls.filterNotNull().distinct().size >= 4)
            MosaicArtwork(mosaicUrls, 54)
        else if (artworkUrl != null) Artwork(artworkUrl, 54, radius = 12)
        else Box(Modifier.size(54.dp).clip(RoundedCornerShape(12.dp))
            .background(Accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Accent, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = TextHi, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 13.sp, color = TextLo)
        }
        trailing()
        Icon(Icons.Filled.ChevronRight, null, tint = TextLo,
            modifier = Modifier.size(22.dp))
    }
}

@Composable
fun SettingsScreen(controller: PlayerController) {
    // Layout mockup 1.0.1: "Pengaturan", grup berlabel kecil
    // (AUDIO/TAMPILAN/PUTAR/LAINNYA) dalam kartu berkelompok, ikon
    // kecil, nilai di kanan, swatch tema lingkaran. Chip aksen tema.
    val state by controller.state.collectAsState()
    var pure by remember { mutableStateOf(Prefs.pureMode) }
    var preferAac by remember { mutableStateOf(Prefs.preferAac) }
    var showBadge by remember { mutableStateOf(Prefs.showBadge) }
    var guestInfo by remember { mutableStateOf(false) }
    var crossfade by remember { mutableStateOf(Prefs.crossfadeSec) }
    var dataSaver by remember { mutableStateOf(Prefs.dataSaver) }
    var diagOpen by remember { mutableStateOf(false) }
    // 1.0.7: update dalam aplikasi (cek manifest resmi, unduh+verifikasi
    // hash, buka installer). Cek otomatis saat Pengaturan dibuka.
    val updateContext = androidx.compose.ui.platform.LocalContext.current
    val updateScope = rememberCoroutineScope()
    var updateInfo by remember {
        mutableStateOf<id.tunebox.data.Updater.UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf("Mengecek versi terbaru…") }
    var updateProgress by remember { mutableStateOf(-1) }
    LaunchedEffect(Unit) {
        val info = id.tunebox.data.Updater.check()
        updateInfo = info
        updateStatus = when {
            info == null -> "Belum bisa mengecek (jaringan/server update)"
            info.isNewer -> "Versi ${info.versionName} tersedia"
            else -> "Sudah versi terbaru"
        }
    }

    // Cadangan + blokir: export/import JSON via SAF, hasil ditampilkan
    // sebagai teks status di grup CADANGAN.
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var blockedTick by remember { mutableStateOf(0) }
    var clearBlockedConfirm by remember { mutableStateOf(false) }
    val exportLauncher = androidx.activity.compose
        .rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts
                .CreateDocument("application/json")) { uri ->
            if (uri != null) updateScope.launch {
                backupStatus = "Menyimpan backup…"
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = LibraryStore.exportBackup()
                        updateContext.contentResolver.openOutputStream(uri)
                            ?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                            ?: error("stream kosong")
                    }.isSuccess
                }
                backupStatus = if (ok) "Backup tersimpan."
                    else "Backup gagal disimpan, coba lagi."
            }
        }
    val importLauncher = androidx.activity.compose
        .rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts
                .OpenDocument()) { uri ->
            if (uri != null) updateScope.launch {
                backupStatus = "Mengimpor backup…"
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = updateContext.contentResolver
                            .openInputStream(uri)
                            ?.use { it.readBytes().toString(Charsets.UTF_8) }
                            ?: error("stream kosong")
                        LibraryStore.importBackup(json)
                    }.getOrDefault(false)
                }
                if (ok) blockedTick++
                backupStatus = if (ok)
                    "Backup berhasil diimpor. Koleksimu sudah dipulihkan."
                    else "File itu bukan backup Tunebox yang valid."
            }
        }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Pengaturan", fontSize = 28.sp, fontWeight = FontWeight.Bold,
                color = TextHi, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
        }
        item { GroupLabel("AUDIO") }
        item {
            GroupCard {
                SettingValueRow(Icons.Filled.HighQuality, "Kualitas audio",
                    if (preferAac) "AAC tertinggi" else "OPUS tertinggi")
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 62.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    TuneChip("Opus tertinggi", selected = !preferAac) {
                        preferAac = false; Prefs.preferAac = false }
                    TuneChip("AAC tertinggi", selected = preferAac) {
                        preferAac = true; Prefs.preferAac = true }
                }
                GroupDivider()
                SettingSwitchRow(Icons.Filled.GraphicEq, "Mode Pure",
                    if (pure) "Tanpa EQ/efek — sinyal apa adanya"
                    else "BassBoost ringan aktif", pure) { v ->
                    pure = v; Prefs.pureMode = v; PlaybackService.applyPureMode(v) }
                GroupDivider()
                SettingSwitchRow(Icons.Filled.DataSaverOn, "Hemat data",
                    "Di jaringan seluler pilih Opus bitrate rendah", dataSaver) { v ->
                    dataSaver = v; Prefs.dataSaver = v }
                GroupDivider()
                SettingSwitchRow(Icons.Filled.Badge, "Badge bitrate",
                    "Format + bitrate nyata di player", showBadge) { v ->
                    showBadge = v; Prefs.showBadge = v }
            }
        }
        item { GroupLabel("TAMPILAN") }
        item {
            GroupCard {
                Row(Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Tema", fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold, color = TextHi)
                        Text(TuneTheme.kind.label, fontSize = 13.sp, color = TextLo)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        ThemeKind.entries.forEach { kind ->
                            ThemeSwatch(kind, selected = TuneTheme.kind == kind) {
                                CrashLog.breadcrumb("ganti tema ${kind.id}")
                                TuneTheme.set(kind)
                            }
                        }
                    }
                }
            }
        }
        item { GroupLabel("PUTAR") }
        item {
            GroupCard {
                SettingValueRow(Icons.Filled.SwapHoriz, "Crossfade",
                    if (crossfade == 0) "Mati" else "$crossfade detik")
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 62.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    listOf(0, 3, 5, 8).forEach { sec ->
                        TuneChip(if (sec == 0) "Mati" else "${sec}d",
                            selected = crossfade == sec) {
                            crossfade = sec; Prefs.crossfadeSec = sec }
                    }
                }
                GroupDivider()
                SettingSwitchRow(Icons.Filled.Radio, "Autoplay radio",
                    "Antrean habis lanjut lagu artis sama / relevan",
                    state.autoplay) { v -> controller.setAutoplay(v) }
                GroupDivider()
                SettingValueRow(Icons.Filled.Bedtime, "Timer tidur",
                    if (state.sleepAtTrackEnd) "Akhir lagu ini"
                    else if (state.sleepEndsAtMs > 0) "Berhenti jam " +
                        java.text.SimpleDateFormat("HH:mm", java.util.Locale("id"))
                            .format(java.util.Date(state.sleepEndsAtMs))
                    else "Mati")
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 62.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    listOf(0 to "Mati", 15 to "15 mnt", 30 to "30 mnt",
                        60 to "60 mnt", -1 to "Akhir lagu")
                        .forEach { (mins, label) ->
                            TuneChip(label,
                                selected = when (mins) {
                                    0 -> state.sleepEndsAtMs == 0L &&
                                        !state.sleepAtTrackEnd
                                    -1 -> state.sleepAtTrackEnd
                                    else -> state.sleepEndsAtMs > 0
                                }) {
                                controller.setSleepTimer(mins) }
                        }
                }
            }
        }
        item { GroupLabel("CADANGAN") }
        item {
            GroupCard {
                SettingValueRow(Icons.Filled.Backup, "Export backup",
                    "File JSON")
                Row(Modifier.padding(start = 62.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    TuneChip("Simpan file", selected = false) {
                        exportLauncher.launch("tunebox-backup.json") }
                    TuneChip("Bagikan", selected = false) {
                        updateScope.launch {
                            backupStatus = "Menyiapkan backup…"
                            val intent = withContext(Dispatchers.IO) {
                                runCatching {
                                    // cache/updates = satu-satunya path
                                    // FileProvider yang ada (file_paths.xml).
                                    val dir = java.io.File(
                                        updateContext.cacheDir, "updates")
                                        .apply { mkdirs() }
                                    val file = java.io.File(
                                        dir, "tunebox-backup.json")
                                    file.writeText(LibraryStore.exportBackup(),
                                        Charsets.UTF_8)
                                    val uri = androidx.core.content.FileProvider
                                        .getUriForFile(updateContext,
                                            updateContext.packageName +
                                                ".fileprovider", file)
                                    android.content.Intent(
                                        android.content.Intent.ACTION_SEND)
                                        .apply {
                                            type = "application/json"
                                            putExtra(android.content.Intent
                                                .EXTRA_STREAM, uri)
                                            addFlags(android.content.Intent
                                                .FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                }.getOrNull()
                            }
                            if (intent != null) {
                                backupStatus = null
                                runCatching { updateContext.startActivity(
                                    android.content.Intent.createChooser(
                                        intent, "Bagikan backup Tunebox")
                                        .addFlags(android.content.Intent
                                            .FLAG_GRANT_READ_URI_PERMISSION)) }
                            } else backupStatus =
                                "Backup gagal disiapkan, coba lagi."
                        }
                    }
                }
                GroupDivider()
                Box(Modifier.clickable {
                    importLauncher.launch(arrayOf("*/*")) }) {
                    SettingValueRow(Icons.Filled.FileOpen, "Import backup",
                        "Pilih file", chevron = true)
                }
                GroupDivider()
                val blockedTracks = remember(blockedTick) {
                    runCatching { LibraryStore.blockedTrackIds().size }
                        .getOrDefault(0) }
                val blockedArtists = remember(blockedTick) {
                    runCatching { LibraryStore.blockedArtists().size }
                        .getOrDefault(0) }
                SettingValueRow(Icons.Filled.Block, "Lagu & artis diblokir",
                    "$blockedTracks lagu · $blockedArtists artis")
                if (blockedTracks + blockedArtists > 0) {
                    Row(Modifier.padding(start = 62.dp, end = 16.dp,
                        bottom = 12.dp)) {
                        TuneChip("Bersihkan blokir", selected = false) {
                            clearBlockedConfirm = true }
                    }
                }
                backupStatus?.let { status ->
                    Text(status, fontSize = 13.sp, color = TextLo,
                        modifier = Modifier.padding(start = 62.dp, end = 16.dp,
                            bottom = 12.dp))
                }
            }
        }
        item { GroupLabel("LAINNYA") }
        item {
            GroupCard {
                Box(Modifier.clickable { guestInfo = true }) {
                    SettingValueRow(Icons.Filled.Person, "Tanpa Login",
                        "Langsung putar", chevron = true)
                }
                GroupDivider()
                Box(Modifier.clickable {
                    val bugUrl = "https://github.com/signy99/tunebox/issues/new" +
                        "?title=" + android.net.Uri.encode(
                            "[Bug] Tunebox " +
                            id.tunebox.BuildConfig.VERSION_NAME) +
                        "&body=" + android.net.Uri.encode(
                            "Model HP: " + android.os.Build.MANUFACTURER +
                            " " + android.os.Build.MODEL +
                            "\nAndroid: " + android.os.Build.VERSION.RELEASE +
                            "\nVersi Tunebox: " +
                            id.tunebox.BuildConfig.VERSION_NAME +
                            "\n\nMasalahnya:\n\nLangkah sampai error:\n")
                    runCatching { updateContext.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(bugUrl))) }
                }) {
                    SettingValueRow(Icons.Filled.BugReport, "Lapor bug",
                        "GitHub Issues", chevron = true)
                }
                GroupDivider()
                Box(Modifier.clickable { diagOpen = !diagOpen }) {
                    SettingValueRow(Icons.Filled.MonitorHeart, "Diagnosis",
                        "Versi " + id.tunebox.BuildConfig.VERSION_NAME, chevron = true)
                }
                if (diagOpen) {
                    Column(Modifier.padding(start = 62.dp, end = 16.dp, bottom = 14.dp)) {
                        Text("State: ${state.playbackState} • " +
                            "playWhenReady: ${state.playWhenReady} • " +
                            "volume: ${state.volume}",
                            style = MaterialTheme.typography.bodySmall, color = TextLo)
                        val diagPos by controller.positionMs.collectAsState()
                        Text("Posisi: ${fmtTime(diagPos)} / ${fmtTime(state.durationMs)}" +
                            " • buffered: ${fmtTime(state.bufferedMs)}",
                            style = MaterialTheme.typography.bodySmall, color = TextLo)
                        state.format?.let {
                            Text("Format diputar: ${it.clientName} itag ${it.itag} ${it.badge}",
                                style = MaterialTheme.typography.bodySmall, color = TextLo)
                        }
                        val settingsContext = androidx.compose.ui.platform.LocalContext.current
                        val diagText = remember { CrashLog.diagnosisText(settingsContext) }
                        Spacer(Modifier.height(10.dp))
                        Text("Crash & breadcrumb terakhir",
                            fontWeight = FontWeight.SemiBold, color = TextHi)
                        Text(diagText, style = MaterialTheme.typography.bodySmall,
                            color = TextLo)
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.padding(top = 10.dp)) {
                            val clipboard = androidx.compose.ui.platform
                                .LocalClipboardManager.current
                            TuneChip("Salin diagnosis", selected = false) {
                                clipboard.setText(
                                    androidx.compose.ui.text.AnnotatedString(diagText))
                            }
                            TuneChip("Bagikan", selected = false) {
                                val send = android.content.Intent(
                                    android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_TEXT, diagText)
                                }
                                settingsContext.startActivity(
                                    android.content.Intent.createChooser(
                                        send, "Kirim diagnosis Tunebox"))
                            }
                        }
                        var sentryStatus by remember { mutableStateOf("") }
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.padding(top = 10.dp)) {
                            TuneChip("Kirim laporan tes", selected = false) {
                                sentryStatus = id.tunebox.data.CrashReporter
                                    .sendTest(settingsContext)
                            }
                        }
                        if (sentryStatus.isNotBlank()) Text(sentryStatus,
                            style = MaterialTheme.typography.bodySmall, color = TextLo,
                            modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("Agar lagu lanjut saat layar mati",
                            fontWeight = FontWeight.SemiBold, color = TextHi)
                        Text("HyperOS bisa membunuh Tunebox di latar. " +
                            "Kunci Tunebox di recent apps (tekan lama kartu " +
                            "aplikasi, pilih kunci/gembok), lalu set baterai " +
                            "Tunebox ke \"Tidak dibatasi\" lewat tombol di bawah.",
                            style = MaterialTheme.typography.bodySmall, color = TextLo)
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp),
                            modifier = Modifier.padding(top = 8.dp)) {
                            TuneChip("Pengaturan baterai", selected = false) {
                                runCatching {
                                    settingsContext.startActivity(
                                        android.content.Intent(
                                            android.provider.Settings
                                                .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }.onFailure {
                                    runCatching {
                                        settingsContext.startActivity(
                                            android.content.Intent(
                                                android.provider.Settings
                                                    .ACTION_APPLICATION_DETAILS_SETTINGS,
                                                android.net.Uri.parse(
                                                    "package:" + settingsContext.packageName)))
                                    }
                                }
                            }
                        }
                        Text("Sentry: " + if (id.tunebox.data.CrashReporter.isActive)
                            "aktif" else "belum aktif",
                            style = MaterialTheme.typography.bodySmall, color = TextLo)
                        val diag = InnerTube.lastDiagnostics
                        if (diag.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Text("Diagnosis stream terakhir",
                                fontWeight = FontWeight.SemiBold, color = TextHi)
                            diag.forEach { line ->
                                Text(line, style = MaterialTheme.typography.bodySmall,
                                    color = TextLo)
                            }
                        }
                    }
                }
                GroupDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.SystemUpdate, null, tint = TextLo,
                            modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Perbarui aplikasi", fontSize = 16.sp,
                                fontWeight = FontWeight.Medium, color = TextHi)
                            Text(updateStatus, fontSize = 13.sp, color = TextLo)
                        }
                        Text("Versi " + id.tunebox.BuildConfig.VERSION_NAME,
                            fontSize = 14.sp, color = TextLo)
                    }
                    updateInfo?.takeIf { it.isNewer }?.let { info ->
                        if (info.notes.isNotBlank()) Text(info.notes,
                            fontSize = 13.sp, color = TextLo,
                            modifier = Modifier.padding(top = 8.dp))
                        if (updateProgress in 0..100) {
                            LinearProgressIndicator(
                                progress = { updateProgress / 100f },
                                color = Accent,
                                modifier = Modifier.fillMaxWidth()
                                    .padding(top = 10.dp))
                            Text("Mengunduh… $updateProgress%",
                                fontSize = 13.sp, color = TextLo,
                                modifier = Modifier.padding(top = 6.dp))
                        } else {
                            Row(Modifier.padding(top = 10.dp)) {
                                TuneChip("Perbarui ke ${info.versionName}",
                                    selected = true) {
                                    if (!id.tunebox.data.Updater
                                            .canInstall(updateContext)) {
                                        updateStatus = "Izinkan Tunebox " +
                                            "menginstall aplikasi, lalu kembali"
                                        runCatching { updateContext.startActivity(
                                            id.tunebox.data.Updater
                                                .installPermissionIntent(updateContext)) }
                                    } else {
                                        updateProgress = 0
                                        updateScope.launch {
                                            runCatching {
                                                val apk = id.tunebox.data.Updater
                                                    .download(updateContext, info) {
                                                        updateProgress = it }
                                                updateProgress = -1
                                                updateContext.startActivity(
                                                    id.tunebox.data.Updater
                                                        .installIntent(updateContext, apk))
                                            }.onFailure {
                                                updateProgress = -1
                                                updateStatus = "Unduhan gagal: " +
                                                    (it.message ?: "coba lagi")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                GroupDivider()
                SettingValueRow(Icons.Filled.Info, "Tentang Tunebox", "Versi " + id.tunebox.BuildConfig.VERSION_NAME)
                GroupDivider()
                // Sosmed pembuat (permintaan boss 21 Des): Threads saja.
                // Tombol donasi Saweria menyusul setelah boss memberi
                // link-nya — jangan pasang link mati.
                Box(Modifier.clickable {
                    runCatching { updateContext.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(
                                "https://www.threads.com/@heisigny"))) }
                }) {
                    SettingValueRow(Icons.Filled.AlternateEmail, "Threads pembuat",
                        "@heisigny", chevron = true)
                }
            }
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
    if (guestInfo) {
        TuneAlertDialog(
            onDismissRequest = { guestInfo = false },
            title = { Text("Tanpa Login", color = TextHi) },
            text = { Text("Tunebox memutar tanpa login. Kualitas mengikuti yang " +
                "diizinkan server untuk sesi guest — biasanya Opus ~150-160 kbps, " +
                "di atas AAC 128 akun free YouTube Music. Format Premium 256 kbps " +
                "tidak bisa dibuka tanpa akun Premium.", color = TextLo) },
            confirmButton = { TextButton(onClick = { guestInfo = false }) {
                Text("Mengerti", color = Accent) } },
        )
    }
    if (clearBlockedConfirm) {
        TuneAlertDialog(
            onDismissRequest = { clearBlockedConfirm = false },
            title = { Text("Bersihkan blokir?", color = TextHi) },
            text = { Text("Semua lagu dan artis yang diblokir akan bisa " +
                "muncul lagi di rekomendasi dan autoplay.", color = TextLo) },
            confirmButton = { TextButton(onClick = {
                LibraryStore.clearBlocked()
                blockedTick++
                clearBlockedConfirm = false
                backupStatus = "Blokir dibersihkan."
            }) { Text("Bersihkan", color = Accent) } },
            dismissButton = { TextButton(
                onClick = { clearBlockedConfirm = false }) {
                Text("Batal", color = TextLo) } },
        )
    }
}

@Composable
fun GroupLabel(text: String) {
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextLo,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp))
}

@Composable
fun SettingValueRow(icon: ImageVector, title: String, value: String,
                    chevron: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextLo, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            color = TextHi, modifier = Modifier.weight(1f))
        Text(value, fontSize = 14.sp, color = TextLo)
        if (chevron) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Filled.ChevronRight, null, tint = TextLo,
                modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun SettingSwitchRow(icon: ImageVector, title: String, subtitle: String,
                     checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextLo, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = TextHi)
            Text(subtitle, fontSize = 13.sp, color = TextLo)
        }
        Switch(checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Accent, checkedThumbColor = Color.White,
                checkedBorderColor = Accent,
                uncheckedTrackColor = Surface2, uncheckedThumbColor = TextLo,
                uncheckedBorderColor = Outline))
    }
}

@Composable
fun MiniPlayer(track: Track, badge: String?, isPlaying: Boolean, isLoading: Boolean,
               waitingForNetwork: Boolean = false,
               positionFlow: kotlinx.coroutines.flow.StateFlow<Long>,
               durationMs: Long,
               onToggle: () -> Unit, onNext: () -> Unit,
               onPrev: () -> Unit, onOpen: () -> Unit,
               direction: Int = 1) {
    val haptic = LocalHapticFeedback.current
    var dragX by remember { mutableStateOf(0f) }
    var favTick by remember { mutableStateOf(0) }
    val isFav = remember(track.id, favTick) { LibraryStore.isFavorite(track.id) }
    val pos by positionFlow.collectAsState()
    val progress = if (durationMs > 0) pos.toFloat() / durationMs else 0f
    val barColor = if (TuneTheme.palette.dark)
        Color.White.copy(alpha = 0.10f) else CardBg
    // Bar melayang membulat ala Spotify (clean-room): margin dari tepi,
    // di atas bottom nav, warna mengikuti cover lagu, progres tipis di
    // dasar bar, cover kecil + judul/artis + tambah (favorit) + play.
    Surface(
        color = barColor,
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp,
            if (TuneTheme.palette.dark) Color.White.copy(alpha = 0.18f)
            else Outline),
        shadowElevation = 10.dp,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column {
            // Geser kiri = berikutnya, kanan = sebelumnya; ketuk = player penuh.
            Row(Modifier.fillMaxWidth()
                .pointerInput(track.id) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragX = 0f },
                        onHorizontalDrag = { _, amount -> dragX += amount },
                        onDragEnd = {
                            when {
                                dragX < -90f -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onNext() }
                                dragX > 90f -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onPrev() }
                            }
                            dragX = 0f
                        },
                        onDragCancel = { dragX = 0f },
                    )
                }
                .clickable { onOpen() }
                .padding(start = 10.dp, end = 6.dp, top = 9.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // Animasi arah sama dengan player: next dari kanan,
                // previous dari kiri.
                AnimatedContent(targetState = track, label = "miniTrack",
                    modifier = Modifier.weight(1f),
                    transitionSpec = {
                        (slideInHorizontally { direction * it / 3 } + fadeIn())
                            .togetherWith(
                                slideOutHorizontally { -direction * it / 3 } + fadeOut())
                    }) { shown ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Artwork(shown.artworkUrl, 44, radius = 10)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(shown.title, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold, color = TextHi)
                            Text(if (waitingForNetwork) "Menunggu koneksi…"
                                else listOf(shown.artist, badge).filterNotNull()
                                    .joinToString(" • "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextLo)
                        }
                    }
                }
                IconButton(onClick = {
                    LibraryStore.toggleFavorite(track); favTick++
                }) {
                    Icon(if (isFav) Icons.Filled.CheckCircle else Icons.Filled.AddCircleOutline,
                        if (isFav) "Di favorit" else "Tambah ke favorit",
                        tint = if (isFav) Accent else TextLo)
                }
                if (isLoading) CircularProgressIndicator(
                    Modifier.size(26.dp), color = Accent)
                else IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onToggle() }) {
                    Icon(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (isPlaying) "Jeda" else "Putar", tint = TextHi,
                        modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Filled.SkipNext, "Berikutnya", tint = TextHi)
                }
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(50)),
                color = GoldBadge, trackColor = TextLo.copy(alpha = 0.30f))
            Spacer(Modifier.height(6.dp))
        }
    }
}


@Composable
fun ThemeSwatch(kind: ThemeKind, selected: Boolean, onClick: () -> Unit) {
    val (bg, accent) = when (kind) {
        ThemeKind.ELEGAN -> Color(0xFF151A1F) to Color(0xFF7FA8C9)
        ThemeKind.GLASS -> Color(0xFF4A4F53) to Color(0xFF3AB8A6)
        ThemeKind.MINIMAL -> Color(0xFFFFFFFF) to Color(0xFF14B8A6)
    }
    val short = when (kind) {
        ThemeKind.ELEGAN -> "Elegan"
        ThemeKind.GLASS -> "Glass Blur"
        ThemeKind.MINIMAL -> "Putih"
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }) {
        Box(Modifier.size(46.dp).clip(CircleShape).background(bg)
            .border(if (selected) 2.dp else 1.dp,
                if (selected) Accent else Outline, CircleShape),
            contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Filled.Check, "Tema aktif",
                tint = accent, modifier = Modifier.size(22.dp))
            else Box(Modifier.size(14.dp).clip(CircleShape).background(accent))
        }
        Spacer(Modifier.height(6.dp))
        Text(short, fontSize = 11.sp,
            color = if (selected) Accent else TextLo,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}
