package id.tunebox

import android.view.LayoutInflater
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import id.tunebox.data.Entity
import id.tunebox.data.Track
import id.tunebox.player.PlayerUiState
import id.tunebox.ui.AppBackground
import id.tunebox.ui.ArtCache
import id.tunebox.ui.DetailNav
import id.tunebox.ui.HomeContent
import id.tunebox.ui.PlayerScreen
import id.tunebox.ui.ThemeKind
import id.tunebox.ui.TuneTheme
import id.tunebox.ui.TuneboxTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test

/** QC visual 1.1.0: layout tablet dua panel + widget 4x2/4x1. */
class TabletWidgetScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(
            screenWidth = 1600, screenHeight = 2560))

    private val tracks = listOf(
        Track("1", "Senja di Pelabuhan", "Larasati", "test://cover-kuat", 228_000),
        Track("2", "Hati-Hati di Jalan", "Tulus", null, 242_000),
        Track("3", "Evaluasi", "Hindia", null, 204_000),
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

    private fun seedCover() {
        val bmp = android.graphics.Bitmap.createBitmap(
            240, 240, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        cv.drawColor(android.graphics.Color.rgb(214, 72, 28))
        val paint = android.graphics.Paint()
        paint.color = android.graphics.Color.rgb(122, 28, 160)
        cv.drawCircle(120f, 105f, 78f, paint)
        ArtCache.seedCache("test://cover-kuat", bmp)
    }

    @Composable
    private fun Screen(content: @Composable () -> Unit) {
        TuneTheme.set(ThemeKind.ELEGAN)
        TuneboxTheme { AppBackground { content() } }
    }

    @Test fun tabletDuaPanel() {
        seedCover()
        paparazzi.snapshot(name = "tablet_dua_panel") {
            Screen {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1.15f).fillMaxHeight()) {
                        HomeContent("Selamat malam",
                            listOf("Semua", "Pop", "Galau"),
                            "Semua", {}, tracks, tracks, false, null, nav,
                            hero = tracks[0], heroIsResume = true,
                            heroPositionMs = 72_000L)
                    }
                    Box(Modifier.weight(0.85f).fillMaxHeight()) {
                        PlayerScreen(state, MutableStateFlow(42_000L),
                            "OPUS 160 kbps",
                            {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
    }

    @Test fun widget() {
        paparazzi.snapshot(name = "widget_4x2_4x1") {
            Screen {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    AndroidView(factory = { ctx ->
                        LayoutInflater.from(ctx).inflate(
                            R.layout.widget_tunebox_large, null).apply {
                            findViewById<android.widget.TextView>(R.id.widget_title)
                                .text = "Senja di Pelabuhan"
                            findViewById<android.widget.TextView>(R.id.widget_artist)
                                .text = "Larasati"
                            findViewById<android.widget.TextView>(R.id.widget_badge)
                                .text = "OPUS 160 KBPS"
                            findViewById<android.widget.TextView>(R.id.widget_lyric)
                                .apply { visibility = android.view.View.VISIBLE
                                    text = "\u266a kapal pulang membawa rindu" }
                            findViewById<android.widget.TextView>(R.id.widget_pos)
                                .text = "1:12"
                            findViewById<android.widget.TextView>(R.id.widget_remain)
                                .text = "-2:36"
                            findViewById<android.widget.ProgressBar>(
                                R.id.widget_progress).progress = 316
                            val bmp = android.graphics.Bitmap.createBitmap(
                                288, 288, android.graphics.Bitmap.Config.ARGB_8888)
                            val cv = android.graphics.Canvas(bmp)
                            cv.drawColor(android.graphics.Color.rgb(214, 72, 28))
                            val paint = android.graphics.Paint()
                            paint.color = android.graphics.Color.rgb(122, 28, 160)
                            cv.drawCircle(150f, 120f, 95f, paint)
                            paint.color = android.graphics.Color.rgb(255, 200, 90)
                            cv.drawCircle(210f, 70f, 42f, paint)
                            findViewById<android.widget.ImageView>(R.id.widget_cover)
                                .setImageBitmap(bmp)
                        }
                    })
                    Box(Modifier.padding(top = 20.dp)) {
                        AndroidView(factory = { ctx ->
                            LayoutInflater.from(ctx).inflate(
                                R.layout.widget_tunebox_small, null).apply {
                                findViewById<android.widget.TextView>(R.id.widget_title)
                                    .text = "Senja di Pelabuhan"
                                findViewById<android.widget.TextView>(R.id.widget_artist)
                                    .text = "Larasati"
                            }
                        })
                    }
                }
            }
        }
    }

    @Test fun lirikKaraoke() {
        val lines = listOf(
            id.tunebox.data.LyricLine(0, "Senja turun di pelabuhan"),
            id.tunebox.data.LyricLine(4000, "Kapal pulang membawa rindu"),
            id.tunebox.data.LyricLine(8000, "Namamu masih di bibirku"),
            id.tunebox.data.LyricLine(12000, "Meski jarak memisahkan kita"),
            id.tunebox.data.LyricLine(16000, "Aku tetap menunggumu"),
        )
        val track = id.tunebox.data.Track("t1", "Senja di Pelabuhan", "Larasati", "test://cover-kuat", 228_000)
        val state = id.tunebox.player.PlayerUiState(
            queue = listOf(track), index = 0, isPlaying = true, durationMs = 228000,
        )
        paparazzi.snapshot {
            id.tunebox.ui.TuneTheme.set(id.tunebox.ui.ThemeKind.ELEGAN)
            id.tunebox.ui.TuneboxTheme {
                id.tunebox.ui.AppBackground {
                id.tunebox.ui.LyricsScreen(
                    state = state,
                    positionFlow = kotlinx.coroutines.flow.MutableStateFlow(10000L),
                    onToggle = {}, onNext = {}, onPrev = {}, onSeek = {}, onClose = {},
                    seedLyrics = id.tunebox.data.LyricsResult(lines, synced = true),
                )
                }
            }
        }
    }
}
