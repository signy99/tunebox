package id.tunebox.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Penangkap crash persisten (1.0.1): stack trace + waktu + versi +
 * breadcrumb terakhir ditulis SINKRON ke file di filesDir dengan
 * flush+fsync sebelum proses mati — bukan SharedPreferences async
 * yang bisa hilang saat proses dibunuh. Dipasang di Application
 * (paling awal) dan PlaybackService.
 *
 * Breadcrumb: aksi terakhir (buka layar, putar, next, ganti tema,
 * jaringan putus) ke file bergilir kecil, ikut ditampilkan di
 * Pengaturan > Diagnosis. Kalau app close tanpa exception Java
 * (OOM kill/native), breadcrumb terakhir tetap terbaca.
 */
object CrashLog {
    private const val CRASH_FILE = "last-crash.log"
    private const val CRUMB_FILE = "breadcrumbs.log"
    private const val MAX_CRUMB_BYTES = 16 * 1024
    @Volatile private var installed = false
    @Volatile private var appContext: Context? = null
    @Volatile var lastAction: String = "app start"
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                writeSync(File(app.filesDir, CRASH_FILE),
                    formatCrash(app, thread.name, error,
                        System.currentTimeMillis(), lastAction,
                        breadcrumbs(app)))
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        breadcrumb("app start")
    }

    /** Catat aksi terakhir; ringan, append sinkron, file dibatasi. */
    fun breadcrumb(action: String) {
        lastAction = action
        CrashReporter.breadcrumb(action)
        val app = appContext ?: return
        runCatching {
            val f = File(app.filesDir, CRUMB_FILE)
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            FileOutputStream(f, true).use { out ->
                out.write("$stamp $action\n".toByteArray())
                out.flush(); out.fd.sync()
            }
            if (f.length() > MAX_CRUMB_BYTES) {
                val tail = f.readText().takeLast(MAX_CRUMB_BYTES / 2)
                writeSync(f, tail)
            }
        }
    }

    fun breadcrumbs(context: Context): String = runCatching {
        File(context.filesDir, CRUMB_FILE).takeIf { it.exists() }
            ?.readText()?.takeLast(4000).orEmpty()
    }.getOrDefault("")

    fun lastCrash(context: Context): String? = runCatching {
        File(context.filesDir, CRASH_FILE)
            .takeIf { it.exists() && it.length() > 0 }
            ?.readText()?.take(8000)
    }.getOrNull()

    /** Teks diagnosis lengkap untuk disalin/dibagikan boss ke chat. */
    fun diagnosisText(context: Context): String {
        val crash = lastCrash(context)
        val crumbs = breadcrumbs(context)
        return buildString {
            append("Tunebox Diagnosis\n")
            append(crash ?: "Tidak ada crash Java tercatat " +
                "(bila app close sendiri, kemungkinan dibunuh sistem/OOM — " +
                "lihat breadcrumb terakhir di bawah).")
            append("\n\nBreadcrumb terakhir:\n")
            append(crumbs.ifBlank { "(kosong)" })
        }
    }

    private fun writeSync(file: File, text: String) {
        FileOutputStream(file, false).use { out ->
            out.write(text.toByteArray())
            out.flush(); out.fd.sync()
        }
    }

    fun formatCrash(context: Context?, threadName: String, error: Throwable,
                    atMs: Long, action: String = "", crumbs: String = ""): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        val when_ = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date(atMs))
        val version = context?.let {
            runCatching {
                val info = it.packageManager.getPackageInfo(it.packageName, 0)
                "${info.versionName} (${info.longVersionCode})"
            }.getOrNull()
        } ?: "?"
        return "Crash $when_ versi=$version thread=$threadName\n" +
            "Aksi terakhir: $action\n" +
            sw.toString().lineSequence().take(80).joinToString("\n") +
            if (crumbs.isNotBlank()) "\n\nBreadcrumb:\n$crumbs" else ""
    }
}
