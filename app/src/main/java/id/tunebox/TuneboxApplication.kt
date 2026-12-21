package id.tunebox

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import id.tunebox.data.CrashLog
import id.tunebox.data.CrashReporter
import id.tunebox.data.LibraryStore
import id.tunebox.data.PoTokenMinter
import id.tunebox.data.Prefs
import id.tunebox.ui.ArtCache

/** 1.0.3 forensik kematian proses: breadcrumb fg/bg, layar,
 *  onTrimMemory, memori berkala. Bila HyperOS/LMK membunuh proses
 *  (bukan exception Java), breadcrumb terakhir menunjukkan sebab. */
class TuneboxApplication : Application() {
    private var startedActivities = 0
    private val handler = Handler(Looper.getMainLooper())
    override fun onCreate() {
        super.onCreate()
        runCatching { CrashLog.init(this) }
        runCatching { Prefs.init(this) }
        runCatching { LibraryStore.init(this) }
        runCatching { CrashReporter.init(this) }
        runCatching { PoTokenMinter.init(this) }
        runCatching { registerForensics() }
    }
    private fun memoryLine(): String {
        val am = getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo(); am?.getMemoryInfo(info)
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
        return "mem avail=${info.availMem / 1048576}MB low=${info.lowMemory} heap=${heapMb}MB"
    }
    private fun registerForensics() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                if (startedActivities++ == 0) CrashLog.breadcrumb("app foreground ${memoryLine()}")
            }
            override fun onActivityStopped(a: Activity) {
                if (--startedActivities == 0) CrashLog.breadcrumb("app background ${memoryLine()}")
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                CrashLog.breadcrumb("layar ${if (i.action == Intent.ACTION_SCREEN_OFF) "mati" else "nyala"} ${memoryLine()}")
            }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) })
        handler.postDelayed(object : Runnable {
            override fun run() { CrashLog.breadcrumb(memoryLine()); handler.postDelayed(this, 120_000) }
        }, 120_000)
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching { CrashLog.breadcrumb("onTrimMemory level=$level ${memoryLine()}") }
        runCatching { ArtCache.trim(level) }
    }
    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { CrashLog.breadcrumb("onLowMemory ${memoryLine()}") }
        runCatching { ArtCache.trim(TRIM_MEMORY_COMPLETE) }
    }
}
