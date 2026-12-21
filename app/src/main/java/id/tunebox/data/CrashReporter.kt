package id.tunebox.data

import android.content.Context
import id.tunebox.BuildConfig
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.android.core.SentryAndroid
import io.sentry.protocol.SentryId

/**
 * Crash reporting publik (Sentry) 1.0.1 — pilihan boss untuk umum.
 * Aktif HANYA bila DSN tersedia (BuildConfig.SENTRY_DSN dari
 * sentry.properties lokal, tidak di-commit) DAN user opt-in.
 * Tanpa DSN: app jalan normal, laporan lokal Diagnosis tetap bekerja.
 * Data teknis saja: stack trace, versi, breadcrumb aksi terakhir.
 */
object CrashReporter {
    @Volatile private var started = false

    val hasDsn: Boolean get() = BuildConfig.SENTRY_DSN.isNotBlank()
    val isActive: Boolean get() = started

    fun init(context: Context) {
        if (started) return
        if (!hasDsn) { CrashLog.breadcrumb("sentry init gagal: DSN kosong"); return }
        if (!Prefs.crashReportOptIn) { CrashLog.breadcrumb("sentry init dilewati: opt-out"); return }
        runCatching {
            SentryAndroid.init(context.applicationContext) { options ->
                options.dsn = BuildConfig.SENTRY_DSN
                options.isEnableAutoSessionTracking = true
                options.isAttachStacktrace = true
                options.environment = "production"
                options.release = "tunebox@${BuildConfig.VERSION_NAME}"
                // Data teknis saja: jangan kirim PII default.
                options.isSendDefaultPii = false
            }
            started = true
            Sentry.setTag("last_action", CrashLog.lastAction)
        }.onSuccess { CrashLog.breadcrumb("sentry init ok") }
            .onFailure { CrashLog.breadcrumb("sentry init gagal: ${it.javaClass.simpleName} ${it.message}") }
    }

    /** Tes pipeline: kirim event tes, boss verifikasi di dashboard. */
    fun sendTest(context: Context): String {
        if (!started) init(context)
        if (!started) return "Sentry belum aktif (DSN/opt-in)"
        val id = runCatching {
            Sentry.captureException(RuntimeException("Tunebox laporan tes 1.0.3"))
        }.getOrNull()
        runCatching { Sentry.flush(5000) }
        CrashLog.breadcrumb("sentry laporan tes dikirim id=$id")
        return if (id != null) "Laporan tes terkirim, cek dashboard Sentry" else "Gagal mengirim laporan tes"
    }

    fun setOptIn(context: Context, enabled: Boolean) {
        Prefs.crashReportOptIn = enabled
        if (enabled) init(context)
        else if (started) {
            runCatching { Sentry.close() }
            started = false
        }
    }

    fun breadcrumb(action: String) {
        if (!started) return
        runCatching {
            Sentry.addBreadcrumb(Breadcrumb().apply {
                message = action
                category = "tunebox"
                level = io.sentry.SentryLevel.INFO
            })
            Sentry.setTag("last_action", action)
        }
    }

    fun capture(error: Throwable): SentryId? =
        if (started) runCatching { Sentry.captureException(error) }.getOrNull()
        else null
}
