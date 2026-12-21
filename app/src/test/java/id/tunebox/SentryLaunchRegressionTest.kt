package id.tunebox

import io.sentry.Sentry
import io.sentry.SentryOptions
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regresi crash launch 1.0.1 (18 Des 2026): SentryInitProvider
 * auto-init berjalan SEBELUM Application.onCreate dan memanggil
 * Sentry.init tanpa DSN di manifest -> IllegalArgumentException
 * "DSN is required" -> force close instan tiap buka app, tanpa
 * laporan Sentry maupun crash log lokal.
 * Fix 1.0.2: auto-init mati + provider dihapus di manifest,
 * init hanya manual terbungkus runCatching.
 */
class SentryLaunchRegressionTest {
    @Test fun sentryInitTanpaDsnMemangMelempar() {
        var threw = false
        try { Sentry.init(SentryOptions()) }
        catch (e: IllegalArgumentException) { threw = true }
        finally { Sentry.close() }
        assertTrue("Sentry.init tanpa DSN harus melempar (akar crash 1.0.1)", threw)
    }

    @Test fun manifestMematikanAutoInitSentry() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).first { it.exists() }.readText()
        assertTrue(manifest.contains("io.sentry.auto-init"))
        assertTrue(manifest.contains("SentryInitProvider"))
        assertTrue(manifest.contains("tools:node=\"remove\""))
    }
}
