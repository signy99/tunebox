package id.tunebox.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import id.tunebox.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Update dalam aplikasi (1.0.7, permintaan boss: tidak lagi unduh APK
 * dari chat). Manifest + APK di-hosting di Cloudflare Pages proyek
 * terpisah tunebox-update (stabil, diupdate tiap rilis oleh Muse).
 * Keamanan: manifest hanya dari host resmi, APK hanya dari host yang
 * sama, ukuran + SHA-256 wajib cocok sebelum installer dibuka.
 */
object Updater {
    const val MANIFEST_URL = "https://tunebox-update.pages.dev/update.json"
    private const val HOST = "tunebox-update.pages.dev"

    data class UpdateInfo(
        val versionCode: Int, val versionName: String, val apkUrl: String,
        val sha256: String, val sizeBytes: Long, val notes: String,
        val minVersionCode: Int = 0,
    ) {
        val isNewer: Boolean get() = versionCode > BuildConfig.VERSION_CODE
        /** Wajib update: versi terpasang di bawah minimum manifest. */
        val isMandatory: Boolean
            get() = isMandatoryFor(BuildConfig.VERSION_CODE, minVersionCode)
    }

    /** Logika murni update wajib (unit-testable). */
    fun isMandatoryFor(installedCode: Int, minVersionCode: Int): Boolean =
        minVersionCode > 0 && installedCode < minVersionCode

    /** Parse manifest update.json (dipakai check() + unit test). */
    fun parseManifest(body: String): UpdateInfo {
        val j = JSONObject(body)
        return UpdateInfo(
            versionCode = j.getInt("versionCode"),
            versionName = j.getString("versionName"),
            apkUrl = j.getString("apkUrl"),
            sha256 = j.getString("sha256").lowercase(),
            sizeBytes = j.optLong("sizeBytes", 0L),
            notes = j.optString("notes", ""),
            minVersionCode = j.optInt("minVersionCode", 0),
        )
    }

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val req = okhttp3.Request.Builder().url(MANIFEST_URL)
                .header("Cache-Control", "no-cache").build()
            val body = InnerTube.httpClient.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                resp.body!!.string()
            }
            val info = parseManifest(body)
            val uri = Uri.parse(info.apkUrl)
            check(uri.scheme == "https" && uri.host == HOST) {
                "URL APK bukan host resmi" }
            info
        }.onFailure {
            CrashLog.breadcrumb("cek update gagal: ${it.message}")
        }.getOrNull()
    }

    /** Unduh APK + verifikasi ukuran/hash. onProgress 0..100. */
    suspend fun download(context: Context, info: UpdateInfo,
                         onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "tunebox-${info.versionName}.apk")
            val tmp = File(dir, "tunebox-${info.versionName}.part")
            val req = okhttp3.Request.Builder().url(info.apkUrl).build()
            InnerTube.httpClient.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                val body = resp.body!!
                val total = if (info.sizeBytes > 0) info.sizeBytes
                    else body.contentLength()
                var done = 0L
                tmp.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (total > 0)
                                onProgress((done * 100 / total).toInt()
                                    .coerceIn(0, 100))
                        }
                    }
                }
            }
            if (info.sizeBytes > 0) check(tmp.length() == info.sizeBytes) {
                "Ukuran APK tidak cocok" }
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            check(hash == info.sha256) { "Hash APK tidak cocok, unduhan dibatalkan" }
            tmp.renameTo(target)
            CrashLog.breadcrumb("update terunduh+terverifikasi: ${info.versionName}")
            target
        }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 ||
            context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName))

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
