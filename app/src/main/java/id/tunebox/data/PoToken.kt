package id.tunebox.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * PO token minter lewat WebView tersembunyi (1.4.0).
 *
 * Latar: 21 Des 2026 IP 4G boss ter-flag bot menyeluruh — SEMUA client
 * InnerTube menjawab LOGIN_REQUIRED "konfirmasi Anda bukan bot", sesi
 * segar pun sama. Client saja tidak bisa menembus; yang diminta server
 * adalah bukti origin dari BotGuard. Pola ini yang dipakai NewPipe
 * (PoTokenWebView), LibreTube, dan Kopuz: WebView Chromium asli
 * menjalankan VM BotGuard, integrity token di-cache (~12 jam), lalu
 * PO token di-mint lokal per binding:
 *  - binding videoId     -> serviceIntegrityDimensions.poToken di
 *                           player request (content-bound)
 *  - binding visitorData -> parameter pot= di URL stream (session-bound)
 *
 * Gagal mint tidak pernah crash dan tidak menghalangi jalur lama:
 * mint() mengembalikan null dan resolve jalan seperti 1.3.1.
 */
object PoTokenMinter {

    // UA desktop Chrome: UA WebView bawaan ("; wv") dan UA non-WebKit
    // membuat token tidak valid (catatan rustypipe-botguard).
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutex = Mutex()
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String?>>()

    @Volatile private var appContext: Context? = null
    @Volatile private var webView: WebView? = null
    @Volatile private var readyDeferred: CompletableDeferred<Boolean>? = null
    @Volatile private var readyUntilMs: Long = 0L
    @Volatile private var lastFailureMs: Long = 0L
    @Volatile private var lastFailureReason: String? = null

    /** Panggil sekali dari Application. Prewarm di latar supaya mint
     *  pertama tidak menambah loading putar pertama. */
    fun init(context: Context) {
        appContext = context.applicationContext
        mainHandler.postDelayed({
            Thread {
                kotlinx.coroutines.runBlocking {
                    runCatching { ensureReady() }
                }
            }.start()
        }, 2_500)
    }

    private class Bridge {
        @JavascriptInterface
        fun onReady(ttlSecs: Int) {
            // Refresh di 80% TTL server (pola Kopuz), minimal 10 menit.
            val ttlMs = if (ttlSecs > 0) ttlSecs * 1000L else 12 * 3600_000L
            readyUntilMs = System.currentTimeMillis() + (ttlMs * 4 / 5).coerceAtLeast(600_000L)
            InnerTube.addDiagnostic("PO token: minter siap, TTL integrity ${ttlSecs}s")
            readyDeferred?.complete(true)
        }

        @JavascriptInterface
        fun onInitError(message: String) {
            lastFailureMs = System.currentTimeMillis()
            lastFailureReason = message
            InnerTube.addDiagnostic("PO token: init gagal: $message")
            readyDeferred?.complete(false)
        }

        @JavascriptInterface
        fun onToken(id: Int, token: String) {
            pending.remove(id)?.complete(token.takeIf { it.length >= 80 })
        }

        @JavascriptInterface
        fun onError(id: Int, message: String) {
            lastFailureMs = System.currentTimeMillis()
            lastFailureReason = message
            InnerTube.addDiagnostic("PO token: mint gagal: $message")
            pending.remove(id)?.complete(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = WEB_UA
            loadsImagesAutomatically = false
            blockNetworkImage = true
            mediaPlaybackRequiresUserGesture = true
        }
        wv.addJavascriptInterface(Bridge(), "TuneboxPoBridge")
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // Script minter baru ada sesudah halaman selesai dimuat;
                // evaluate sebelum itu hilang diam-diam.
                view?.evaluateJavascript("window.initPo && window.initPo()", null)
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?,
            ) {
                // Hanya error frame utama yang berarti; subresource
                // BotGuard yang gagal akan muncul sebagai init gagal.
                if (request?.isForMainFrame == true) {
                    InnerTube.addDiagnostic(
                        "PO token: WebView error ${error?.errorCode} ${error?.description}")
                }
            }
        }
        // Ukuran nyata + resume: WebView 0x0/tidak terpasang bisa
        // membuat timer/rAF BotGuard tidak jalan.
        wv.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
        )
        wv.layout(0, 0, 1080, 1920)
        wv.onResume()
        val html = context.assets.open("po_token.html").bufferedReader().use { it.readText() }
        // Origin youtube.com supaya fetch WAA same-site seperti web player.
        wv.loadDataWithBaseURL("https://www.youtube.com/", html, "text/html", "UTF-8", null)
        return wv
    }

    /** Pastikan minter siap. false = tidak tersedia, pakai jalur lama. */
    private suspend fun ensureReady(): Boolean {
        if (webView != null && System.currentTimeMillis() < readyUntilMs) return true
        // Cooldown sesudah gagal: jangan menghajar BotGuard berulang
        // dalam semenit (pola request bot memperdalam flag IP).
        if (System.currentTimeMillis() - lastFailureMs < 60_000L) return false
        val ctx = appContext ?: return false
        return mutex.withLock {
            if (webView != null && System.currentTimeMillis() < readyUntilMs) {
                return@withLock true
            }
            if (System.currentTimeMillis() - lastFailureMs < 60_000L) {
                return@withLock false
            }
            val deferred = CompletableDeferred<Boolean>()
            readyDeferred = deferred
            withContext(Dispatchers.Main) {
                runCatching {
                    webView?.destroy()
                    webView = createWebView(ctx)
                }.onFailure {
                    lastFailureMs = System.currentTimeMillis()
                    lastFailureReason = it.message
                    InnerTube.addDiagnostic("PO token: WebView gagal dibuat: ${it.message}")
                    deferred.complete(false)
                }
            }
            // Init pertama: Create + VM + snapshot + GenerateIT.
            val ok = withTimeoutOrNull(25_000L) { deferred.await() } ?: false
            if (!ok && lastFailureMs == 0L) {
                lastFailureMs = System.currentTimeMillis()
                lastFailureReason = "init timeout"
                InnerTube.addDiagnostic("PO token: init timeout 25 dtk")
            }
            ok
        }
    }

    /**
     * Mint PO token untuk [binding] (videoId atau visitorData).
     * null bila minter tidak tersedia/gagal — pemanggil lanjut jalur lama.
     */
    suspend fun mint(binding: String): String? {
        if (binding.isBlank()) return null
        if (!ensureReady()) return null
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<String?>()
        pending[id] = deferred
        withContext(Dispatchers.Main) {
            val wv = webView
            if (wv == null) {
                pending.remove(id)?.complete(null)
            } else {
                wv.evaluateJavascript(
                    "window.mintPo(${JSONObject.quote(binding)}, $id)", null)
            }
        }
        // Mint lokal sesudah init seharusnya <1 dtk; 10 dtk batas aman.
        val token = withTimeoutOrNull(10_000L) { deferred.await() }
        if (token == null) pending.remove(id)
        return token
    }
}
