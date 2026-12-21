package id.tunebox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import id.tunebox.data.Entity
import id.tunebox.data.Track
import id.tunebox.player.PlayerController
import id.tunebox.player.PlayerUiState
import id.tunebox.ui.AppBackground
import id.tunebox.ui.ArtCache
import id.tunebox.ui.DetailNav
import id.tunebox.ui.HomeContent
import id.tunebox.ui.LibraryScreen
import id.tunebox.ui.LyricsScreen
import id.tunebox.ui.MiniPlayer
import id.tunebox.ui.PlayerScreen
import id.tunebox.ui.QueueScreen
import id.tunebox.ui.SearchScreen
import id.tunebox.ui.SettingsScreen
import id.tunebox.ui.ThemeKind
import id.tunebox.ui.TuneTheme
import id.tunebox.ui.TuneboxTheme
import id.tunebox.ui.TuneDialogSurface
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test

/** Verifikasi visual 1.0.1: render layar utama x 3 tema di JVM,
 *  dibandingkan mata dengan mockup sebelum APK dikirim. */
class ScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6)

    private val tracks = listOf(
        Track("1", "Kalah Lagi", "Biru Baru", "test://cover-kuat", 228_000),
        Track("2", "Hati-Hati di Jalan", "Tulus", "test://cover-kuat", 242_000),
        Track("3", "Evaluasi", "Hindia", "test://cover-kuat", 204_000),
        Track("4", "Sampai Jadi Debu", "Banda Neira", null, 236_000),
        Track("5", "Akad", "Payung Teduh", null, 252_000),
    )
    private val nav = object : DetailNav {
        override fun openArtist(id: String) {}
        override fun openCollection(entity: Entity) {}
        override fun openGenre(name: String, query: String) {}
        override fun playQueue(tracks: List<Track>, index: Int,
                               context: String, shuffle: Boolean,
                               resumeMs: Long) {}
        override fun back() {}
    }
    private val state = PlayerUiState(queue = tracks, index = 0,
        contextLabel = "Rekomendasi", isPlaying = true, durationMs = 228_000)

    @Composable
    private fun Screen(kind: ThemeKind, content: @Composable () -> Unit) {
        TuneTheme.set(kind)
        // Pengaturan 1.2.0 memakai launcher file (export/import backup):
        // sediakan registry palsu agar render Paparazzi tidak crash.
        val registry = androidx.compose.runtime.remember {
            object : androidx.activity.result.ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int,
                    contract: androidx.activity.result.contract
                        .ActivityResultContract<I, O>, input: I,
                    options: androidx.core.app.ActivityOptionsCompat?) {}
            }
        }
        val owner = androidx.compose.runtime.remember {
            object : androidx.activity.result.ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.activity.compose.LocalActivityResultRegistryOwner
                provides owner) {
            TuneboxTheme { AppBackground { content() } }
        }
    }

    private fun snap(name: String, content: @Composable (ThemeKind) -> Unit) {
        for (kind in ThemeKind.entries) {
            paparazzi.snapshot(name = "${name}_${kind.id}") { content(kind) }
        }
    }

    @Test fun home() = snap("home") { kind ->
        Screen(kind) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    HomeContent("Selamat pagi",
                        listOf("Semua", "Pop", "Galau", "Dangdut", "Jazz", "Lo-fi"),
                        "Semua", {}, tracks, tracks, false, null, nav,
                        hero = tracks[0], heroIsResume = true,
                        heroPositionMs = 72_000L,
                        artistName = "Biru Baru", artistTracks = tracks,
                        chartTracks = tracks)
                }
                MiniPlayer(tracks[0], "OPUS 144 kbps", true, false,
                    positionFlow = MutableStateFlow(42_000L),
                    durationMs = 228_000, onToggle = {}, onNext = {},
                    onPrev = {}, onOpen = {})
            }
        }
    }

    @Test fun search() = snap("cari") { kind -> Screen(kind) { SearchScreen(nav) } }

    @Test fun library() = snap("koleksi") { kind ->
        Screen(kind) { LibraryScreen(state, nav, onPlay = {}) }
    }

    @Test fun player() {
        // 1.0.6: cover berwarna kuat (oranye-merah jenuh) agar glow
        // Now Playing terbukti jelas di render 3 tema, tanpa jaringan.
        val bmp = android.graphics.Bitmap.createBitmap(
            240, 240, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        cv.drawColor(android.graphics.Color.rgb(214, 72, 28))
        val paint = android.graphics.Paint()
        paint.color = android.graphics.Color.rgb(122, 28, 160)
        cv.drawCircle(120f, 105f, 78f, paint)
        paint.color = android.graphics.Color.WHITE
        paint.textSize = 64f; paint.isFakeBoldText = true
        cv.drawText("BIRU", 28f, 72f, paint)
        ArtCache.seedCache("test://cover-kuat", bmp)
        snap("nowplaying") { kind ->
        Screen(kind) {
            PlayerScreen(state, MutableStateFlow(42_000L), "OPUS 144 kbps",
                {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
        }
    }

    @Test fun lyrics() = snap("lirik") { kind ->
        Screen(kind) {
            LyricsScreen(state, MutableStateFlow(42_000L), {}, {}, {}, {}, {})
        }
    }

    // 1.0.5: dialog di atas latar ramai (teks Crossfade/Timer tidur
    // seperti screenshot boss) — permukaan harus buram, teks latar
    // tidak boleh tembus di tema mana pun, terutama Glass Blur.
    @Test fun dialog() = snap("dialog") { kind ->
        Screen(kind) {
            Box(Modifier.fillMaxSize().padding(20.dp)) {
                Column {
                    Text("Crossfade  Mati  3d  5d  8d")
                    Text("Timer tidur  Mati  15 mnt  30 mnt  60 mnt")
                    Text("Badge bitrate  Format + bitrate nyata di player")
                    Text("Tema  Elegan  Glass Blur  Putih")
                }
                Box(Modifier.fillMaxSize().padding(top = 120.dp)) {
                    TuneDialogSurface(
                        title = { Text("Tanpa Login") },
                        text = { Text("Tunebox memutar tanpa login. Kualitas " +
                            "mengikuti yang diizinkan server untuk sesi guest " +
                            "— biasanya Opus ~150-160 kbps.") },
                        confirmButton = { TextButton(onClick = {}) { Text("Mengerti") } },
                    )
                }
            }
        }
    }

    @Test fun queue() = snap("antrean") { kind ->
        Screen(kind) { QueueScreen(state, {}, {}, {}) }
    }

    @Test fun settings() = snap("pengaturan") { kind ->
        Screen(kind) {
            SettingsScreen(PlayerController(paparazzi.context))
        }
    }
}
