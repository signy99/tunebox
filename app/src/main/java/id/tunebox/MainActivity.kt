package id.tunebox

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import id.tunebox.ui.TuneboxTheme
import androidx.compose.material3.Surface
import androidx.core.content.ContextCompat
import id.tunebox.data.CrashLog
import id.tunebox.data.LibraryStore
import id.tunebox.data.Prefs
import id.tunebox.player.PlayerController
import id.tunebox.ui.TuneTheme
import id.tunebox.ui.TuneboxApp
import id.tunebox.ui.openPlayerSignal

class MainActivity : ComponentActivity() {
    private lateinit var controller: PlayerController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // 1.0.2 fail-safe: inisialisasi tidak boleh membunuh launch.
        runCatching { CrashLog.init(applicationContext) }
        runCatching { Prefs.init(applicationContext) }
        runCatching { TuneTheme.load() }
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true) openPlayerSignal++
        runCatching { LibraryStore.init(applicationContext) }
        controller = PlayerController.get(applicationContext)
        controller.connect()
        setContent {
            TuneboxTheme {
                Surface { TuneboxApp(controller) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Klik Dynamic Island/notifikasi saat app sudah jalan (singleTop).
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) openPlayerSignal++
    }

    override fun onDestroy() {
        // Jangan release saat rotasi; MediaController dilepas saat activity benar-benar selesai.
        if (isFinishing) controller.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "id.tunebox.OPEN_PLAYER"
    }
}
