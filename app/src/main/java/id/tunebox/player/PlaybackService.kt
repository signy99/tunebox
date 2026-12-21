package id.tunebox.player

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.BassBoost
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import id.tunebox.MainActivity
import id.tunebox.R
import id.tunebox.data.CrashLog
import id.tunebox.data.InnerTube
import id.tunebox.data.Prefs

/**
 * Layanan pemutaran. Mode Pure (default): tanpa AudioProcessor tambahan.
 *
 * Dynamic Island HyperOS 2 / notifikasi media (perbaikan 1.0.0):
 * MediaSession WAJIB punya sessionActivity (PendingIntent eksplisit ke
 * MainActivity, FLAG_IMMUTABLE) — tanpa itu island Xiaomi tampil tapi
 * kliknya tidak membuka app. Notifikasi memakai provider bawaan Media3
 * (MediaStyle + metadata judul/artis/artwork dari MediaItem) dengan
 * small icon Tunebox; contentIntent notifikasi berasal dari
 * sessionActivity yang sama.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.init(this)
        CrashLog.breadcrumb("PlaybackService onCreate")
        // OkHttp yang SAMA dengan preflight InnerTube (URL googlevideo
        // terikat jalur IP sesi).
        val httpFactory = OkHttpDataSource.Factory(InnerTube.httpClient)
        val upstream = DataSource.Factory {
            httpFactory.setUserAgent(currentUserAgent).createDataSource()
        }
        // Cache stream LRU TIDAK dipasang di 1.0.0: artefak
        // media3-datasource-cache tidak ada di cache Gradle VM dan
        // tidak bisa diunduh (repo lokal menolak). Buffer besar +
        // pre-resolve menutup kebutuhan utamanya; cache menyusul
        // bila artefaknya tersedia.
        val dataSourceFactory = upstream
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            // Buffer 60-120 dtk (1.0.0): buffer lama 15-30 dtk gampang
            // habis di jaringan seluler -> buffering + stream gagal
            // (bukti screenshot boss 18 Des, putus di 0:07).
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // 1.2.1: bunyi pertama lebih cepat (1 dtk buffer
                    // awal, 2 dtk sesudah rebuffer; sebelumnya 2,5/5
                    // dtk ikut menyumbang loading putar pertama).
                    .setBufferDurationsMs(45_000, 90_000, 1_000, 2_000)
                    .build())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.volume = 1f
        // 1.0.3: jaga CPU+jaringan saat layar mati/background agar
        // HyperOS tidak membunuh proses di tengah lagu.
        runCatching { player.setWakeMode(C.WAKE_MODE_NETWORK) }
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                CrashLog.breadcrumb("player isPlaying=$isPlaying")
            }
            override fun onPlaybackStateChanged(state: Int) {
                CrashLog.breadcrumb("player state=$state")
            }
        })
        activePlayer = player
        Prefs.init(this)
        applyPureMode(Prefs.pureMode)

        // Klik Dynamic Island / notifikasi -> buka Tunebox ke Now Playing.
        val openApp = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_PLAYER, true)
        }
        val sessionActivity = PendingIntent.getActivity(
            this, 1001, openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setNotificationId(1002)
                .setChannelId("tunebox_playback")
                .setChannelName(R.string.notif_channel_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_stat_tunebox) }
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    /**
     * Minimize -> lagu TETAP menyala. Geser dari recent apps -> lagu MATI.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        mediaSession?.player?.apply {
            pause()
            stop()
            clearMediaItems()
        }
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { bassBoost?.release() }; bassBoost = null
        activePlayer = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var activePlayer: ExoPlayer? = null
        @Volatile private var bassBoost: BassBoost? = null

        fun applyPureMode(pure: Boolean) {
            val player = activePlayer ?: return
            try {
                if (pure) {
                    bassBoost?.enabled = false
                } else {
                    val bb = bassBoost ?: BassBoost(0, player.audioSessionId).also { bassBoost = it }
                    bb.setStrength(600)
                    bb.enabled = true
                }
            } catch (e: Exception) { /* perangkat tanpa audiofx: abaikan */ }
        }

        @Volatile var currentUserAgent: String =
            "com.google.ios.youtube/20.11.6 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
    }
}
