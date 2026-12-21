package id.tunebox.player

import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import android.media.MediaCodecList
import id.tunebox.data.CrashLog
import id.tunebox.data.InnerTube
import id.tunebox.data.LibraryStore
import id.tunebox.data.LyricLine
import id.tunebox.data.Lyrics
import id.tunebox.data.Prefs
import id.tunebox.data.StreamFormat
import id.tunebox.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import kotlin.random.Random

enum class RepeatMode { OFF, ALL, ONE }

/** Logika indeks lagu berikutnya (murni, unit-testable): lagu selesai
 *  (auto) lanjut ke berikutnya; akhir antrean + repeat mati = null
 *  (berhenti sah); repeat ALL memutar balik; shuffle memakai indeks
 *  yang sudah dipilih di muka agar bisa di-pre-resolve. */
object QueueLogic {
    fun nextIndex(queueSize: Int, index: Int, auto: Boolean,
                  repeat: RepeatMode, shuffle: Boolean,
                  shuffleTarget: Int?): Int? {
        if (queueSize == 0 || index < 0) return null
        if (auto && repeat == RepeatMode.ONE) return index
        if (shuffle && queueSize > 1)
            return shuffleTarget?.takeIf { it in 0 until queueSize && it != index }
                ?: (index + 1) % queueSize
        if (index + 1 < queueSize) return index + 1
        return if (repeat == RepeatMode.ALL || !auto) 0 else null
    }

    /** Saring hasil radio: buang yang sudah di antrean / baru diputar
     *  (tidak mengulang beruntun), yang diblokir (lagu/artis), dedup,
     *  batasi jumlah. */
    fun filterRadio(fetched: List<Track>, knownIds: Set<String>,
                    limit: Int = 20,
                    blockedIds: Set<String> = emptySet(),
                    blockedArtists: Set<String> = emptySet()): List<Track> {
        val artists = blockedArtists.map { it.lowercase() }.toSet()
        return fetched.filter {
            it.id !in knownIds && it.id !in blockedIds &&
                it.artist.lowercase() !in artists
        }.distinctBy { it.id }.take(limit)
    }

    /** Kantong shuffle Fisher-Yates: permutasi SEMUA indeks antrean,
     *  lagu aktif (currentIndex valid) selalu di depan — sisanya
     *  (drop(1)) adalah urutan putar siklus ini, tiap lagu tepat
     *  sekali sebelum siklus habis (true shuffle anti-repeat). */
    fun shuffledOrder(size: Int, currentIndex: Int,
                      random: Random = Random.Default): List<Int> {
        if (size <= 0) return emptyList()
        val rest = (0 until size).filter { it != currentIndex }.toMutableList()
        for (i in rest.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = rest[i]; rest[i] = rest[j]; rest[j] = tmp
        }
        return if (currentIndex in 0 until size) listOf(currentIndex) + rest
            else rest
    }

    /** Siklus shuffle baru: permutasi penuh yang TIDAK mulai dengan
     *  lagu terakhir siklus sebelumnya (avoidFirst), agar lagu yang
     *  baru selesai tidak langsung terulang di awal siklus baru. */
    fun reshuffledOrder(size: Int, avoidFirst: Int,
                        random: Random = Random.Default): List<Int> {
        val order = shuffledOrder(size, -1, random).toMutableList()
        if (size > 1 && order.first() == avoidFirst) {
            val tmp = order[0]; order[0] = order[1]; order[1] = tmp
        }
        return order
    }
}

data class PlayerUiState(
    val queue: List<Track> = emptyList(),
    val index: Int = -1,
    val contextLabel: String = "",
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val format: StreamFormat? = null,
    val error: String? = null,
    /** Pemberitahuan kecil non-dialog (mis. lagu dilewati karena
     *  stream ditolak server). Ditampilkan sebagai snackbar. */
    val notice: String? = null,
    val playbackState: String = "IDLE",
    val bufferedMs: Long = 0L,
    val volume: Float = 1f,
    val playWhenReady: Boolean = false,
    /** Epoch ms kapan sleep timer mematikan lagu (0 = tidak aktif). */
    val sleepEndsAtMs: Long = 0L,
    /** Sleep timer mode akhir lagu: berhenti sesudah lagu ini. */
    val sleepAtTrackEnd: Boolean = false,
    /** trackId yang sedang di-download offline. */
    val downloadingIds: Set<String> = emptySet(),
    /** DNS/jaringan putus sementara: lagu menunggu, bukan gagal. */
    val waitingForNetwork: Boolean = false,
    /** Arah perpindahan lagu terakhir: +1 next/auto-next, -1 previous.
     *  Dipakai animasi cover/judul agar masuk dari sisi yang benar. */
    val direction: Int = 1,
    /** Autoplay/radio: antrean diperpanjang lagu relevan di akhir. */
    val autoplay: Boolean = Prefs.autoplay,
) {
    val current: Track? get() = queue.getOrNull(index)
}

class PlayerController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private var ticker: Job? = null
    private var posSaveTick = 0
    private var loadJob: Job? = null
    private var candidates: List<StreamFormat> = emptyList()
    private var candidateIndex: Int = 0
    private var currentTrack: Track? = null

    // Penjaga anti-error-basi (bug 0.4.0: badge AAC 50 padahal preflight
    // Opus 163 lolos 206). Setiap lagu baru = generasi baru; setiap
    // kandidat yang dicoba = attempt unik di mediaId. Error player hanya
    // ditangani bila mediaId-nya cocok dengan generasi+kandidat aktif dan
    // attempt itu belum pernah ditangani — error sisa lagu/kandidat lama
    // tidak bisa lagi menggeser candidateIndex lagu baru diam-diam.
    private var generation: Int = 0
    private val handledAttempts = mutableSetOf<String>()
    private var lastEndedMediaId: String? = null
    private var sleepJob: Job? = null
    private var crossfadeJob: Job? = null
    private val downloadJobs = mutableMapOf<String, Job>()
    private var connecting = false
    private var crossfadedGeneration: Int = -1

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    /** Posisi dipisah dari state utama (1.0.0): ticker 2x/detik hanya
     *  menggambar ulang slider/mini player, bukan seluruh pohon UI. */
    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private var reconnectAttempts = 0
    private var bufferingSinceMs = 0L
    private var watchdogGeneration = -1
    private var preResolved: Triple<String, InnerTube.ResolvedStream, Long>? = null
    private var preResolveJob: Job? = null
    private var preResolveForIndex = -1
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var waitingResumeMs = 0L
    private var preResolveFailedAtMs = 0L
    // True shuffle anti-repeat: kantong indeks yang belum diputar di
    // siklus ini (urutan putar berikutnya = depan kantong) + riwayat
    // siklus ini untuk previous. Tiap lagu tepat sekali per siklus.
    private val shuffleBag = mutableListOf<Int>()
    private val shuffleHistory = ArrayDeque<Int>()
    // Gapless 1.1.0: item lagu berikutnya yang sudah ditempel ke
    // antrean ExoPlayer (pre-resolve siap) agar transisi tanpa jeda.
    private var gaplessIndex: Int = -1
    private var gaplessCandidates: List<StreamFormat> = emptyList()
    private var gaplessCandidateIndex: Int = 0
    private var autoAdvance = false
    private var radioJob: Job? = null
    private var radioSeedId: String? = null
    /** ID lagu yang baru diputar sesi ini: radio tidak mengulang beruntun. */
    private val recentPlayedIds = ArrayDeque<String>()
    // Lirik sinkron untuk widget: diambil sekali per lagu, baris aktif
    // dihitung dari posisi di ticker; widget hanya di-update saat
    // baris benar-benar berganti (hemat baterai).
    @Volatile private var lyricLines: List<LyricLine> = emptyList()
    @Volatile private var lyricTrackId: String? = null
    private var lastLyricLine: String = ""
    private var lyricJob: Job? = null
    private var consecutiveAutoFailures = 0
    /** 1.2.1 cadangan berlapis: lagu yang stream-nya ditolak server
     *  sesi ini ditandai agar tidak dicoba berulang-ulang; cache URL
     *  hasil resolve yang masih segar (<30 mnt) agar putar ulang lagu
     *  yang sama tidak resolve dari nol. */
    private val failedTrackIds = mutableSetOf<String>()
    private val resolvedCache =
        mutableMapOf<String, Pair<InnerTube.ResolvedStream, Long>>()
    private val cachingIds = mutableSetOf<String>()
    private var transitionWakeLock: android.os.PowerManager.WakeLock? = null

    /** Pegang CPU selama resolve/transisi lagu: jeda isPlaying=false
     *  saat background adalah saat HyperOS membunuh proses (bukti
     *  breadcrumb boss 18 Des 13:30/13:34). Lepas saat lagu bunyi. */
    private fun holdWakeLock() {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE)
                as android.os.PowerManager
            val wl = transitionWakeLock ?: pm.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "tunebox:transition").apply { setReferenceCounted(false) }
                .also { transitionWakeLock = it }
            wl.acquire(180_000L)
        }
    }
    private fun releaseWakeLock() {
        runCatching {
            transitionWakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    object NetworkRetry {
        val BACKOFF_MS = longArrayOf(2_000, 5_000, 10_000, 20_000, 30_000)
        fun isNetworkFailure(e: Throwable?): Boolean {
            var cur: Throwable? = e
            while (cur != null) {
                if (cur is java.net.UnknownHostException ||
                    cur is java.net.ConnectException ||
                    cur is java.net.SocketTimeoutException) return true
                val m = cur.message.orEmpty()
                if (m.contains("Unable to resolve host", true) ||
                    m.contains("No address associated with hostname", true) ||
                    m.contains("failed to connect", true) ||
                    m.contains("Network is unreachable", true)) return true
                cur = cur.cause
            }
            return false
        }
    }

    private fun attemptId(gen: Int, idx: Int) = "$gen:$idx"

    fun connect() {
        registerNetworkCallback()
        if (controller != null || connecting) return
        connecting = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            connecting = false
            val built = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = built.also { c ->
                c.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _state.value = _state.value.copy(isPlaying = isPlaying)
                        if (!isPlaying) persistQueue()
                        updateWidget()
                        if (isPlaying) {
                            consecutiveAutoFailures = 0
                            releaseWakeLock()
                        }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState != Player.STATE_ENDED) return
                        val mediaId = c.currentMediaItem?.mediaId
                        if (mediaId == null || mediaId == lastEndedMediaId) return
                        if (parseAttempt(mediaId)?.first != generation) return
                        lastEndedMediaId = mediaId
                        if (_state.value.sleepAtTrackEnd) {
                            _state.value = _state.value.copy(
                                sleepAtTrackEnd = false, isPlaying = false)
                            CrashLog.breadcrumb("sleep timer akhir lagu: berhenti")
                            return
                        }
                        next(auto = true)
                    }
                    override fun onMediaItemTransition(
                        mediaItem: MediaItem?, reason: Int) {
                        // Transisi gapless otomatis ke item yang ditempel.
                        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                            return
                        val track = _state.value.queue.getOrNull(gaplessIndex)
                            ?: return
                        if (mediaItem?.mediaId?.substringBefore("|") != track.id)
                            return
                        generation++
                        handledAttempts.clear()
                        candidates = gaplessCandidates
                        candidateIndex = gaplessCandidateIndex
                        currentTrack = track
                        autoAdvance = true
                        if (_state.value.shuffle) {
                            shuffleBag.remove(gaplessIndex)
                            val prevIdx = _state.value.index
                            if (prevIdx >= 0 && prevIdx != gaplessIndex)
                                shuffleHistory.addLast(prevIdx)
                        }
                        preResolved = null; preResolveForIndex = -1
                        val fmt = candidates.getOrNull(candidateIndex)
                        fmt?.let { PlaybackService.currentUserAgent = it.userAgent }
                        LibraryStore.recordHistory(track)
                        LibraryStore.recordPlay(track)
                        Prefs.lastTrackId = track.id; Prefs.lastPositionMs = 0L
                        _positionMs.value = 0L
                        _state.value = _state.value.copy(
                            index = gaplessIndex, direction = 1,
                            isLoading = false, error = null, format = fmt,
                            durationMs = track.durationMs)
                        CrashLog.breadcrumb("gapless lanjut: ${track.title}")
                        gaplessIndex = -1; gaplessCandidates = emptyList()
                        persistQueue(0L)
                        maybeExtendQueueWithRadio()
                        updateWidget()
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        handlePlayerError(c, error)
                    }
                })
            }
            startTicker()
        }, MoreExecutors.directExecutor())
    }

    /** Jaringan kembali -> lanjutkan lagu yang menunggu seketika,
     *  tanpa boss menekan apa pun. */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!_state.value.waitingForNetwork) return
                val gen = generation
                val resumeMs = waitingResumeMs
                InnerTube.addDiagnostic(
                    "Jaringan kembali — lanjutkan lagu dari ${resumeMs}ms")
                loadJob?.cancel()
                loadJob = scope.launch {
                    delay(800)
                    if (gen == generation) resolveAndPlay(gen, resumeMs)
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(), cb)
            networkCallback = cb
        }
    }

    /** mediaId format: "<trackId>|<generation>|<candidateIndex>" */
    private fun parseAttempt(mediaId: String?): Pair<Int, Int>? {
        val parts = mediaId?.split("|") ?: return null
        if (parts.size != 3) return null
        val gen = parts[1].toIntOrNull() ?: return null
        val idx = parts[2].toIntOrNull() ?: return null
        return gen to idx
    }

    private fun handlePlayerError(
        c: MediaController,
        error: androidx.media3.common.PlaybackException,
    ) {
        val httpCode = (error.cause as?
            androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
            ?.responseCode
        val attempt = parseAttempt(c.currentMediaItem?.mediaId)
        if (attempt == null || attempt.first != generation ||
            attempt.second != candidateIndex ||
            !handledAttempts.add(attemptId(attempt.first, attempt.second))
        ) {
            InnerTube.addDiagnostic(
                "Abaikan error basi/duplikat (mediaId=${c.currentMediaItem?.mediaId}, " +
                    "aktif gen=$generation kandidat=$candidateIndex): ${error.errorCodeName}")
            return
        }
        val failed = candidates.getOrNull(candidateIndex)
        val gen = generation
        val isNetwork = error.errorCode in setOf(
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        ) || httpCode == 403
        // Koneksi putus tengah lagu: sambung ulang OTOMATIS diam-diam
        // (sesi segar + resolve ulang + lanjut dari posisi terakhir),
        // bukan dialog error. Maks 3x dengan jeda naik.
        if (isNetwork) {
            reconnectAttempts++
            val resumeMs = _positionMs.value
            waitingResumeMs = resumeMs
            InnerTube.addDiagnostic(
                "Stream putus (${error.errorCodeName}) — menunggu koneksi, " +
                    "retry backoff dari ${resumeMs}ms")
            loadJob?.cancel()
            loadJob = scope.launch {
                _state.value = _state.value.copy(isLoading = true, error = null,
                    waitingForNetwork = true)
                resolveWithNetworkRetry(gen, resumeMs)
            }
            return
        }
        // Fallback format: turun SATU tingkat per kegagalan nyata.
        loadJob?.cancel()
        loadJob = scope.launch {
            var idx = candidateIndex + 1
            while (idx < candidates.size) {
                if (gen != generation) return@launch
                val fmt = candidates[idx]
                val code = InnerTube.preflight(fmt)
                InnerTube.addDiagnostic(
                    "Preflight fallback ${fmt.clientName} itag ${fmt.itag} ${fmt.badge}: HTTP $code")
                if (code in 200..299) {
                    candidateIndex = idx
                    playCandidate(_positionMs.value)
                    return@launch
                }
                idx++
            }
            if (gen == generation &&
                !skipFailedAutoTrack(gen, "semua kandidat gagal: ${error.errorCodeName}")) {
                InnerTube.addDiagnostic(
                    "Semua usaha gagal: ${error.errorCodeName}" +
                        (httpCode?.let { " HTTP $it" } ?: ""))
                releaseWakeLock()
                _state.value = _state.value.copy(
                    isLoading = false,
                    error = "Lagunya belum bisa diputar. Cek koneksi internet, " +
                        "lalu ketuk Coba lagi.",
                )
            }
        }
    }

    /** Resolve stream lagu aktif lalu putar (dipakai playIndex + reconnect). */
    private suspend fun resolveAndPlay(gen: Int, resumeMs: Long = 0L) {
        val track = currentTrack ?: return
        try {
            val opusOk = hasOpusDecoder()
            if (!opusOk) InnerTube.addDiagnostic(
                "Decoder Opus tidak tersedia — memakai AAC tertinggi")
            val resolved = InnerTube.resolvePlayable(track.id,
                rank = { formats ->
                    val pool = if (opusOk) formats
                        else formats.filter { !it.isOpus }.ifEmpty { formats }
                    AudioFormatSelector.ranked(pool, Prefs.preferAac, effectiveDataSaver()) },
                isTopTier = { opusOk &&
                    AudioFormatSelector.isTopTier(it, Prefs.preferAac, effectiveDataSaver()) })
            if (gen != generation) return
            resolvedCache[track.id] = resolved to System.currentTimeMillis()
            failedTrackIds.remove(track.id)
            candidates = resolved.candidates
            candidateIndex = resolved.chosenIndex
            _state.value = _state.value.copy(waitingForNetwork = false)
            playCandidate(resumeMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen != generation) return
            if (NetworkRetry.isNetworkFailure(e) ||
                InnerTube.lastDiagnostics.any {
                    it.contains("Unable to resolve host", true) }) {
                // DNS mati = gangguan sementara, BUKAN lagu gagal.
                waitingResumeMs = resumeMs
                InnerTube.addDiagnostic(
                    "DNS/jaringan putus — menunggu koneksi, retry backoff")
                _state.value = _state.value.copy(isLoading = true, error = null,
                    waitingForNetwork = true)
                resolveWithNetworkRetry(gen, resumeMs, firstDelayIndex = 0)
            } else if (!skipFailedAutoTrack(gen, "resolve gagal: ${e.message}")) {
                InnerTube.addDiagnostic("Resolve gagal: ${e.message}")
                releaseWakeLock()
                _state.value = _state.value.copy(
                    isLoading = false, waitingForNetwork = false,
                    error = "Lagunya belum bisa diputar. Cek koneksi internet, " +
                        "lalu ketuk Coba lagi.",
                )
            }
        }
    }

    /** Retry resolve dengan backoff 2/5/10/20/30 dtk lalu 30 dtk
     *  berulang sampai jaringan pulih atau lagu diganti/dijeda.
     *  ConnectivityManager bisa memotong tunggu ini lebih cepat. */
    private suspend fun resolveWithNetworkRetry(
        gen: Int, resumeMs: Long, firstDelayIndex: Int = 0,
    ) {
        var i = firstDelayIndex
        while (gen == generation) {
            val wait = NetworkRetry.BACKOFF_MS[
                i.coerceAtMost(NetworkRetry.BACKOFF_MS.lastIndex)]
            delay(wait)
            if (gen != generation) return
            InnerTube.addDiagnostic(
                "Retry jaringan ke-${i + 1} setelah ${wait / 1000} dtk")
            runCatching { InnerTube.refreshSession() }
            if (gen != generation) return
            // resolveAndPlay sendiri masuk lagi ke sini bila DNS masih
            // mati; hindari rekursi dalam dengan cek status sesudahnya.
            val before = _state.value.waitingForNetwork
            resolveAndPlayOnce(gen, resumeMs)
            if (!_state.value.waitingForNetwork) return
            if (!before) return
            i++
        }
    }

    /** Satu percobaan resolve tanpa masuk loop retry (dipakai loop). */
    private suspend fun resolveAndPlayOnce(gen: Int, resumeMs: Long) {
        val track = currentTrack ?: return
        try {
            val opusOk = hasOpusDecoder()
            val resolved = InnerTube.resolvePlayable(track.id,
                rank = { formats ->
                    val pool = if (opusOk) formats
                        else formats.filter { !it.isOpus }.ifEmpty { formats }
                    AudioFormatSelector.ranked(pool, Prefs.preferAac, effectiveDataSaver()) },
                isTopTier = { opusOk &&
                    AudioFormatSelector.isTopTier(it, Prefs.preferAac, effectiveDataSaver()) })
            if (gen != generation) return
            resolvedCache[track.id] = resolved to System.currentTimeMillis()
            failedTrackIds.remove(track.id)
            candidates = resolved.candidates
            candidateIndex = resolved.chosenIndex
            _state.value = _state.value.copy(waitingForNetwork = false, error = null)
            playCandidate(resumeMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen != generation) return
            if (NetworkRetry.isNetworkFailure(e) ||
                InnerTube.lastDiagnostics.any {
                    it.contains("Unable to resolve host", true) }) {
                _state.value = _state.value.copy(isLoading = true, error = null,
                    waitingForNetwork = true)
            } else {
                _state.value = _state.value.copy(isLoading = false,
                    waitingForNetwork = false,
                    error = "Lagunya belum bisa diputar. Cek koneksi internet, " +
                        "lalu ketuk Coba lagi.")
            }
        }
    }

    fun release() {
        ticker?.cancel(); loadJob?.cancel(); sleepJob?.cancel(); preResolveJob?.cancel(); radioJob?.cancel()
        crossfadeJob?.cancel()
        downloadJobs.values.forEach { it.cancel() }; downloadJobs.clear()
        controller?.release(); controller = null
        if (holder === this) holder = null
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                val c = controller
                val active = c != null && (c.isPlaying || c.playWhenReady ||
                    c.playbackState == Player.STATE_BUFFERING)
                if (c != null && active) {
                    _positionMs.value = c.currentPosition.coerceAtLeast(0)
                    val pb = when (c.playbackState) {
                        Player.STATE_IDLE -> "IDLE"
                        Player.STATE_BUFFERING -> "BUFFERING"
                        Player.STATE_READY -> "READY"
                        Player.STATE_ENDED -> "ENDED"
                        else -> "?"
                    }
                    val dur = c.duration.takeIf { it > 0 } ?: _state.value.durationMs
                    // State utama hanya berubah bila ada yang benar-benar
                    // berubah (bukan tiap 500 ms).
                    val cur = _state.value
                    if (cur.playbackState != pb || cur.isPlaying != c.isPlaying ||
                        cur.durationMs != dur || cur.playWhenReady != c.playWhenReady ||
                        cur.volume != c.volume) {
                        _state.value = cur.copy(
                            positionMs = _positionMs.value, durationMs = dur,
                            isPlaying = c.isPlaying, playbackState = pb,
                            bufferedMs = c.bufferedPosition.coerceAtLeast(0),
                            volume = c.volume, playWhenReady = c.playWhenReady,
                        )
                    }
                    if (pb == "READY" && c.isPlaying) reconnectAttempts = 0
                    // 1.0.4: simpan posisi tiap ~5 dtk untuk hero
                    // "Lanjut dengarkan" (tulis prefs ringan, bukan tiap tick).
                    if (c.isPlaying && ++posSaveTick >= 10) {
                        posSaveTick = 0
                        currentTrack?.let { Prefs.lastTrackId = it.id }
                        Prefs.lastPositionMs = _positionMs.value
                        persistQueue()
                        id.tunebox.widget.WidgetUpdater.updateProgress(
                            context, _positionMs.value, dur, lastLyricLine)
                    }
                    updateWidgetLyric()
                    maybeWatchdog(c, pb)
                    maybePreResolve(dur)
                    maybeCrossfade()
                    delay(500)
                } else {
                    delay(1_000)
                }
            }
        }
    }

    /** Baris lirik aktif menurut posisi; update widget hanya saat
     *  baris berganti. Tanpa lirik sinkron = baris kosong (disembunyikan). */
    private fun updateWidgetLyric() {
        val lines = lyricLines
        val line = if (lines.isEmpty()) "" else
            lines.lastOrNull { it.timeMs <= _positionMs.value }?.text ?: ""
        if (line != lastLyricLine) {
            lastLyricLine = line
            id.tunebox.widget.WidgetUpdater.updateLyric(context, line)
        }
    }

    /** Buffering macet >10 dtk tanpa error: re-resolve sesi segar sekali. */
    private fun maybeWatchdog(c: MediaController, playbackState: String) {
        if (playbackState != "BUFFERING" || !c.playWhenReady) {
            bufferingSinceMs = 0L
            return
        }
        val now = System.currentTimeMillis()
        if (bufferingSinceMs == 0L) { bufferingSinceMs = now; return }
        if (now - bufferingSinceMs < 10_000) return
        if (watchdogGeneration == generation) return
        watchdogGeneration = generation
        bufferingSinceMs = 0L
        val gen = generation
        val resumeMs = _positionMs.value
        InnerTube.addDiagnostic("Watchdog: buffering >10 dtk — re-resolve sesi segar")
        loadJob?.cancel()
        loadJob = scope.launch {
            runCatching { InnerTube.refreshSession() }
            if (gen == generation) resolveAndPlay(gen, resumeMs)
        }
    }

    /** Siapkan stream lagu berikutnya JAUH sebelum lagu selesai
     *  (sisa <=120 dtk): saat ENDED tinggal putar, tanpa resolve
     *  jaringan di background yang dibunuh HyperOS (bukti boss
     *  18 Des). Bug lama: guard hanya cek hasil, ticker 500 ms
     *  membatalkan+mengulang job resolve terus sehingga pre-resolve
     *  tidak pernah selesai. Sekarang job aktif tidak diganggu. */
    private fun maybePreResolve(durationMs: Long) {
        val s = _state.value
        if (durationMs <= 0 || s.repeat == RepeatMode.ONE) return
        val remaining = durationMs - _positionMs.value
        if (remaining !in 3_000..120_000) return
        val nextIndex = (if (s.shuffle && s.queue.size > 1) peekShuffleNext()
            else QueueLogic.nextIndex(s.queue.size, s.index,
                auto = true, s.repeat, shuffle = false, shuffleTarget = null))
            ?: return
        if (nextIndex == s.index) return
        if (preResolveForIndex == nextIndex &&
            (preResolved != null || preResolveJob?.isActive == true)) return
        if (System.currentTimeMillis() - preResolveFailedAtMs < 15_000) return
        val nextTrack = s.queue.getOrNull(nextIndex) ?: return
        if (LibraryStore.downloadFile(nextTrack.id) != null) return
        preResolveForIndex = nextIndex
        CrashLog.breadcrumb("pre-resolve mulai: ${nextTrack.title} sisa=${remaining / 1000}dtk")
        preResolveJob = scope.launch {
            runCatching {
                val opusOk = hasOpusDecoder()
                val resolved = InnerTube.resolvePlayable(nextTrack.id,
                    rank = { formats ->
                        val pool = if (opusOk) formats
                            else formats.filter { !it.isOpus }.ifEmpty { formats }
                        AudioFormatSelector.ranked(pool, Prefs.preferAac, effectiveDataSaver()) },
                    isTopTier = { opusOk &&
                        AudioFormatSelector.isTopTier(it, Prefs.preferAac, effectiveDataSaver()) })
                preResolved = Triple(nextTrack.id, resolved, System.currentTimeMillis())
                maybeAppendGapless(nextIndex, nextTrack, resolved)
                CrashLog.breadcrumb("pre-resolve siap: ${nextTrack.title}")
                InnerTube.addDiagnostic("Pre-resolve berikutnya siap: ${nextTrack.title}")
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                preResolveFailedAtMs = System.currentTimeMillis()
                preResolveForIndex = -1
                CrashLog.breadcrumb("pre-resolve gagal: ${nextTrack.title} ${it.message}")
                InnerTube.addDiagnostic("Pre-resolve gagal (dicoba lagi): ${it.message}")
            }
        }
    }

    /** Tempel item lagu berikutnya ke antrean player (gapless).
     *  Hanya bila crossfade mati, sleep akhir lagu mati, dan item
     *  aktif memang lagu yang sedang diputar. */
    private fun maybeAppendGapless(nextIndex: Int, nextTrack: Track,
                                   resolved: InnerTube.ResolvedStream) {
        val c = controller ?: return
        val s = _state.value
        if (Prefs.crossfadeSec > 0 || s.sleepAtTrackEnd) return
        if (s.repeat == RepeatMode.ONE) return
        if (c.mediaItemCount != 1) return
        if (c.currentMediaItem?.mediaId?.substringBefore("|") != s.current?.id)
            return
        val fmt = resolved.candidates.getOrNull(resolved.chosenIndex) ?: return
        val item = MediaItem.Builder()
            .setUri(Uri.parse(fmt.url))
            .setMediaId("${nextTrack.id}|${generation + 1}|${resolved.chosenIndex}")
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(nextTrack.title).setArtist(nextTrack.artist)
                .apply { nextTrack.artworkUrl?.let { setArtworkUri(Uri.parse(it)) } }
                .build())
            .build()
        gaplessIndex = nextIndex
        gaplessCandidates = resolved.candidates
        gaplessCandidateIndex = resolved.chosenIndex
        c.addMediaItem(item)
        CrashLog.breadcrumb("gapless ditempel: ${nextTrack.title} ${fmt.badge}")
    }

    /**
     * Crossfade sederhana satu player: menjelang lagu habis (sesuai
     * setelan detik), volume diturunkan bertahap lalu pindah lagu
     * berikutnya dan volume dinaikkan lagi di playCandidate.
     * Default mati (0 detik) agar tidak mengganggu stream.
     */
    private fun maybeCrossfade() {
        val sec = Prefs.crossfadeSec
        if (sec <= 0) return
        val c = controller ?: return
        val s = _state.value
        if (!c.isPlaying || s.repeat == RepeatMode.ONE) return
        if (crossfadedGeneration == generation) return
        val remaining = s.durationMs - _positionMs.value
        if (s.durationMs <= 0 || remaining !in 1..(sec * 1000L)) return
        crossfadedGeneration = generation
        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            val steps = 10
            for (i in steps downTo 1) {
                controller?.volume = i.toFloat() / steps
                delay((sec * 1000L / steps).coerceAtLeast(50))
            }
            next(auto = true)
        }
    }

    /** Sleep timer: jeda setelah sekian menit; 0 = batalkan;
     *  -1 = berhenti di akhir lagu ini. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        controller?.volume = 1f
        if (minutes == -1) {
            removeGaplessItem()
            _state.value = _state.value.copy(
                sleepEndsAtMs = 0L, sleepAtTrackEnd = true)
            return
        }
        if (minutes <= 0) {
            _state.value = _state.value.copy(
                sleepEndsAtMs = 0L, sleepAtTrackEnd = false)
            return
        }
        _state.value = _state.value.copy(sleepAtTrackEnd = false)
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        _state.value = _state.value.copy(sleepEndsAtMs = endsAt)
        sleepJob = scope.launch {
            // Fade volume 30 detik terakhir, bukan mati mendadak.
            val totalMs = minutes * 60_000L
            val fadeMs = 30_000L.coerceAtMost(totalMs)
            delay(totalMs - fadeMs)
            val steps = 30
            for (i in steps downTo 1) {
                controller?.volume = i.toFloat() / steps
                delay(fadeMs / steps)
            }
            controller?.pause()
            controller?.volume = 1f
            _state.value = _state.value.copy(sleepEndsAtMs = 0L)
            CrashLog.breadcrumb("sleep timer: fade selesai, jeda")
        }
    }

    /**
     * Download lagu untuk offline: resolve format terbaik (jalur stream
     * berlapis yang sama), unduh file penuh ke penyimpanan app.
     * Lagu yang sudah ter-download diputar dari file lokal.
     */
    fun download(track: Track) {
        if (LibraryStore.downloadFile(track.id) != null) return
        if (track.id in _state.value.downloadingIds) return
        _state.value = _state.value.copy(
            downloadingIds = _state.value.downloadingIds + track.id)
        downloadJobs[track.id] = scope.launch {
            try {
                val resolved = InnerTube.resolvePlayable(track.id,
                    rank = { formats ->
                        AudioFormatSelector.ranked(formats, Prefs.preferAac) },
                    isTopTier = { AudioFormatSelector.isTopTier(it, Prefs.preferAac, effectiveDataSaver()) })
                val fmt = resolved.candidates[resolved.chosenIndex]
                val target = LibraryStore.downloadTarget(track.id)
                val tmp = File(target.parentFile, track.id + ".part")
                withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(fmt.url)
                        .header("User-Agent", fmt.userAgent).build()
                    InnerTube.httpClient.newCall(req).execute().use { resp ->
                        check(resp.isSuccessful) { "HTTP ${resp.code}" }
                        tmp.outputStream().use { out ->
                            resp.body!!.byteStream().copyTo(out)
                        }
                    }
                    check(tmp.length() > 0) { "file kosong" }
                    tmp.renameTo(target)
                }
                LibraryStore.recordDownload(track)
                InnerTube.addDiagnostic(
                    "Download offline selesai: ${track.title} (${fmt.badge})")
            } catch (e: Exception) {
                InnerTube.addDiagnostic(
                    "Download offline gagal ${track.title}: ${e.message}")
                _state.value = _state.value.copy(
                    error = "Download belum berhasil. Cek koneksi lalu coba lagi.")
            } finally {
                downloadJobs.remove(track.id)
                _state.value = _state.value.copy(
                    downloadingIds = _state.value.downloadingIds - track.id)
            }
        }
    }


    /** Hemat data hanya aktif di jaringan seluler (bukan WiFi). */
    private fun effectiveDataSaver(): Boolean {
        if (!Prefs.dataSaver) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * Autoplay/radio (permintaan boss 21 Des): antrean tidak boleh mati
     * di akhir — klik 1 lagu atau 5 lagu terbaik artis lanjut ke lagu
     * artis sama lalu lagu relevan dari radio InnerTube. Dipanggil
     * setiap lagu mulai; perpanjangan disiapkan jauh sebelum antrean
     * habis agar pre-resolve/gapless tetap jalan. Dedup terhadap
     * antrean + lagu yang baru diputar (tidak mengulang beruntun).
     */
    private fun maybeExtendQueueWithRadio() {
        if (!_state.value.autoplay) return
        val s = _state.value
        if (s.repeat != RepeatMode.OFF || s.sleepAtTrackEnd) return
        if (s.queue.isEmpty() || s.index < 0) return
        val remaining = s.queue.size - 1 - s.index
        if (remaining > 2) return
        val seed = s.queue.last()
        if (radioJob?.isActive == true && radioSeedId == seed.id) return
        radioSeedId = seed.id
        radioJob = scope.launch {
            val fetched = runCatching { InnerTube.radioTracks(seed) }
                .onFailure { CrashLog.breadcrumb("radio gagal: ${it.message}") }
                .getOrDefault(emptyList())
            val cur = _state.value
            if (cur.queue.isEmpty() || cur.queue.last().id != seed.id) return@launch
            val known = cur.queue.map { it.id }.toSet() + recentPlayedIds.toSet() + failedTrackIds
            val fresh = QueueLogic.filterRadio(
                fetched.filterNot { LibraryStore.isBlocked(it) }, known)
            if (fresh.isEmpty()) {
                CrashLog.breadcrumb("radio: tidak ada lagu baru untuk ${seed.title}")
                return@launch
            }
            _state.value = cur.copy(queue = cur.queue + fresh,
                contextLabel = if (cur.contextLabel.isBlank()) "Radio"
                    else cur.contextLabel + " • Radio")
            if (cur.shuffle) shuffleBag.addAll(
                QueueLogic.shuffledOrder(fresh.size, -1)
                    .map { it + cur.queue.size })
            persistQueue()
            CrashLog.breadcrumb("radio: +${fresh.size} lagu relevan sesudah ${seed.title}")
            InnerTube.addDiagnostic("Autoplay radio: antrean diperpanjang ${fresh.size} lagu")
        }
    }

    /**
     * Putar dari konteks tertentu (artis/album/playlist/pencarian/genre):
     * antrian = daftar konteks itu, autoplay lanjut ke lagu berikutnya
     * dari konteks yang sama.
     */
    fun playQueue(tracks: List<Track>, startIndex: Int, contextLabel: String = "",
                  shuffleStart: Boolean = false, resumeMs: Long = 0L) {
        if (tracks.isEmpty()) return
        val shuffle = shuffleStart || _state.value.shuffle
        val order = if (shuffle) QueueLogic.shuffledOrder(tracks.size,
            if (shuffleStart) -1 else startIndex.coerceIn(0, tracks.lastIndex))
            else emptyList()
        val start = if (shuffleStart) order.first()
            else startIndex.coerceIn(0, tracks.lastIndex)
        autoAdvance = false; consecutiveAutoFailures = 0
        preResolved = null; preResolveForIndex = -1
        shuffleBag.clear(); shuffleHistory.clear()
        if (shuffle) shuffleBag.addAll(order.drop(1))
        radioJob?.cancel()
        _state.value = _state.value.copy(
            queue = tracks, index = -1, error = null,
            contextLabel = contextLabel, shuffle = shuffle)
        playIndex(start, resumeMs)
    }

    fun toggleShuffle() {
        invalidatePreResolve()
        val on = !_state.value.shuffle
        shuffleBag.clear(); shuffleHistory.clear()
        if (on) shuffleBag.addAll(QueueLogic.shuffledOrder(
            _state.value.queue.size, _state.value.index).drop(1))
        _state.value = _state.value.copy(shuffle = on)
        persistQueue()
        updateWidget()
    }

    /** Autoplay/radio on/off: simpan pref + state; off = radio
     *  yang sedang jalan dibatalkan, on = langsung siapkan perpanjangan. */
    fun setAutoplay(v: Boolean) {
        Prefs.autoplay = v
        _state.value = _state.value.copy(autoplay = v)
        if (!v) radioJob?.cancel() else maybeExtendQueueWithRadio()
    }

    /** Lagu berikutnya menurut kantong shuffle TANPA mengonsumsi
     *  (untuk pre-resolve/gapless). Kantong habis = siklus baru yang
     *  tidak mulai dengan lagu aktif/terakhir. */
    private fun peekShuffleNext(): Int? {
        val s = _state.value
        if (s.queue.size <= 1) return null
        shuffleBag.removeAll { it !in s.queue.indices || it == s.index }
        if (shuffleBag.isEmpty()) shuffleBag.addAll(
            QueueLogic.reshuffledOrder(s.queue.size, s.index)
                .filter { it != s.index })
        return shuffleBag.firstOrNull()
    }

    /** Simpan antrean persisten (dipulihkan saat app dibuka lagi,
     *  dalam keadaan jeda). Gagal simpan tidak boleh mengganggu putar. */
    private fun persistQueue(positionMs: Long = _positionMs.value,
                             force: Boolean = false) {
        val s = _state.value
        // Antrean kosong biasa tidak menimpa simpanan (mis. event jeda
        // sebelum pulihan); pengosongan sengaja (blokir) pakai force.
        if (s.queue.isEmpty() && !force) return
        runCatching {
            LibraryStore.saveQueue(s.queue, s.index, s.contextLabel,
                s.shuffle, s.repeat.name, positionMs)
        }
    }

    /** Batalkan pre-resolve/gapless basi sesudah antrean/mode berubah. */
    private fun invalidatePreResolve() {
        removeGaplessItem()
        preResolveJob?.cancel()
        preResolved = null; preResolveForIndex = -1
    }

    /** Remap indeks kantong/riwayat sesudah antrean berubah bentuk;
     *  map(old) = indeks baru, atau -1 bila lagu itu hilang. */
    private fun remapShuffleIndices(map: (Int) -> Int) {
        val bag = shuffleBag.map(map).filter { it >= 0 }
        shuffleBag.clear(); shuffleBag.addAll(bag)
        val hist = shuffleHistory.map(map).filter { it >= 0 }
        shuffleHistory.clear(); shuffleHistory.addAll(hist)
    }

    /** Putar lagu ini tepat sesudah lagu aktif. */
    fun playNext(track: Track) {
        val s = _state.value
        if (s.queue.isEmpty() || s.index < 0) {
            playQueue(listOf(track), 0, s.contextLabel); return
        }
        invalidatePreResolve(); radioJob?.cancel()
        val at = s.index + 1
        val q = s.queue.toMutableList().apply { add(at, track) }
        remapShuffleIndices { if (it >= at) it + 1 else it }
        if (s.shuffle) shuffleBag.add(0, at)
        _state.value = s.copy(queue = q)
        persistQueue()
        CrashLog.breadcrumb("playNext: ${track.title}")
    }

    /** Tambah lagu ke akhir antrean (shuffle: posisi acak di kantong
     *  sisa siklus, tetap tepat sekali). */
    fun addToQueue(track: Track) {
        val s = _state.value
        if (s.queue.isEmpty() || s.index < 0) {
            playQueue(listOf(track), 0, s.contextLabel); return
        }
        invalidatePreResolve(); radioJob?.cancel()
        _state.value = s.copy(queue = s.queue + track)
        if (s.shuffle) shuffleBag.add(
            Random.nextInt(shuffleBag.size + 1), s.queue.size)
        persistQueue()
        CrashLog.breadcrumb("addToQueue: ${track.title}")
    }

    /** Pindah item antrean; indeks lagu aktif ikut dijaga. */
    fun moveQueueItem(from: Int, to: Int) {
        val s = _state.value
        if (from !in s.queue.indices || to !in s.queue.indices ||
            from == to) return
        invalidatePreResolve(); radioJob?.cancel()
        val q = s.queue.toMutableList()
        q.add(to, q.removeAt(from))
        fun map(i: Int): Int = when {
            i == from -> to
            from < to && i in (from + 1)..to -> i - 1
            to < from && i in to until from -> i + 1
            else -> i
        }
        remapShuffleIndices(::map)
        _state.value = s.copy(queue = q, index = map(s.index))
        persistQueue()
    }

    /** Hapus item antrean; lagu aktif tidak boleh dihapus dari sini. */
    fun removeQueueItem(i: Int) {
        val s = _state.value
        if (i !in s.queue.indices || i == s.index) return
        invalidatePreResolve(); radioJob?.cancel()
        val q = s.queue.toMutableList().apply { removeAt(i) }
        remapShuffleIndices { if (it == i) -1 else if (it > i) it - 1 else it }
        _state.value = s.copy(queue = q,
            index = if (i < s.index) s.index - 1 else s.index)
        persistQueue()
    }

    /** Simpan seluruh antrean sekarang sebagai playlist. */
    fun saveQueueAsPlaylist(name: String) {
        val q = _state.value.queue
        if (name.isBlank() || q.isEmpty()) return
        runCatching { LibraryStore.savePlaylist(name.trim(), q) }
        CrashLog.breadcrumb("antrean disimpan sebagai playlist: ${name.trim()}")
    }

    /** Blokir lagu ini: simpan, buang dari antrean; bila sedang
     *  diputar langsung lanjut lagu berikutnya. */
    fun blockTrack(track: Track) {
        runCatching { LibraryStore.blockTrack(track) }
        removeBlockedFromQueue { it.id == track.id }
        CrashLog.breadcrumb("blokir lagu: ${track.title}")
    }

    /** Blokir semua lagu artis lagu ini. */
    fun blockArtistOf(track: Track) {
        runCatching { LibraryStore.blockArtist(track.artist) }
        removeBlockedFromQueue { it.artist.equals(track.artist, true) }
        CrashLog.breadcrumb("blokir artis: ${track.artist}")
    }

    private fun removeBlockedFromQueue(blocked: (Track) -> Boolean) {
        val s = _state.value
        if (s.queue.none(blocked)) { persistQueue(); return }
        invalidatePreResolve(); radioJob?.cancel()
        val survivors = s.queue.indices.filter { !blocked(s.queue[it]) }
        val newQueue = survivors.map { s.queue[it] }
        val oldToNew = survivors.withIndex().associate { (n, o) -> o to n }
        val activeBlocked = s.current?.let(blocked) == true
        if (!activeBlocked) {
            remapShuffleIndices { oldToNew[it] ?: -1 }
            _state.value = s.copy(queue = newQueue,
                index = oldToNew[s.index] ?: -1)
            persistQueue()
            return
        }
        if (newQueue.isEmpty()) {
            controller?.pause()
            currentTrack = null
            shuffleBag.clear(); shuffleHistory.clear()
            _positionMs.value = 0L
            _state.value = s.copy(queue = emptyList(), index = -1,
                isPlaying = false, isLoading = false, durationMs = 0L)
            persistQueue(0L, force = true)
            updateWidget()
            return
        }
        // Target: berikutnya menurut kantong/urutan yang selamat,
        // kalau tidak ada ambil lagu selamat pertama.
        val targetOld = (if (s.shuffle) shuffleBag.firstOrNull { it in oldToNew }
            else (s.index + 1 until s.queue.size).firstOrNull { it in oldToNew })
            ?: survivors.first()
        val target = oldToNew.getValue(targetOld)
        remapShuffleIndices { oldToNew[it] ?: -1 }
        shuffleBag.remove(target)
        _state.value = s.copy(queue = newQueue, index = target)
        playIndex(target, direction = 1)
    }

    fun cycleRepeat() {
        val next = when (_state.value.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        invalidatePreResolve()
        _state.value = _state.value.copy(repeat = next)
        persistQueue()
        updateWidget()
    }

    /** Buang item gapless yang terlanjur ditempel (mode putar berubah). */
    private fun removeGaplessItem() {
        val c = controller ?: return
        if (gaplessIndex >= 0 && c.mediaItemCount > 1) {
            runCatching { c.removeMediaItem(c.mediaItemCount - 1) }
        }
        gaplessIndex = -1; gaplessCandidates = emptyList()
    }

    private fun updateWidget() {
        val s = _state.value
        id.tunebox.widget.WidgetUpdater.update(
            context, s.current, s.isPlaying, s.format?.badge,
            _positionMs.value, s.durationMs, s.shuffle, s.repeat,
            lyricLine = lastLyricLine)
    }

    fun playIndex(index: Int, resumeMs: Long = 0L, direction: Int? = null) {
        val track = _state.value.queue.getOrNull(index) ?: return
        loadJob?.cancel(); crossfadeJob?.cancel()
        val gen = ++generation
        handledAttempts.clear()
        candidates = emptyList()
        candidateIndex = 0
        currentTrack = track
        holdWakeLock()
        CrashLog.breadcrumb("putar ${track.title} — ${track.artist} auto=$autoAdvance")
        reconnectAttempts = 0
        bufferingSinceMs = 0L
        LibraryStore.recordHistory(track)
        LibraryStore.recordPlay(track)
        gaplessIndex = -1; gaplessCandidates = emptyList()
        Prefs.lastTrackId = track.id
        if (resumeMs <= 1_000) Prefs.lastPositionMs = 0L
        _positionMs.value = resumeMs.coerceAtLeast(0L)
        if (_state.value.shuffle) {
            shuffleBag.remove(index)
            val prevIdx = _state.value.index
            if (direction != -1 && prevIdx >= 0 && prevIdx != index)
                shuffleHistory.addLast(prevIdx)
        }
        _state.value = _state.value.copy(index = index,
            direction = direction ?: if (index >= _state.value.index) 1 else -1,
            isLoading = true, error = null, format = null, positionMs = 0, waitingForNetwork = false)
        recentPlayedIds.remove(track.id); recentPlayedIds.addLast(track.id)
        if (lyricTrackId != track.id) {
            lyricTrackId = track.id; lyricLines = emptyList(); lastLyricLine = ""
            lyricJob?.cancel()
            lyricJob = scope.launch {
                val res = runCatching { Lyrics.fetch(track) }.getOrNull()
                if (lyricTrackId == track.id && res?.synced == true) {
                    lyricLines = res.lines
                    CrashLog.breadcrumb("lirik widget siap: ${res.lines.size} baris")
                }
            }
        }
        while (recentPlayedIds.size > 50) recentPlayedIds.removeFirst()
        persistQueue(resumeMs.coerceAtLeast(0L))
        maybeExtendQueueWithRadio()
        // Sudah ter-download / ter-cache? Putar dari file lokal,
        // tanpa jaringan — lapisan cadangan saat server menolak.
        (LibraryStore.downloadFile(track.id)
            ?: LibraryStore.cacheFile(track.id))?.let { file ->
            candidates = listOf(StreamFormat(
                itag = 0, mimeType = "audio/offline", bitrateBps = 0,
                url = file.absolutePath, clientName = "OFFLINE"))
            candidateIndex = 0
            playCandidate(resumeMs)
            return
        }
        // Hasil pre-resolve lagu ini masih segar (<30 menit)? Pakai.
        val pre = preResolved
        if (pre != null && pre.first == track.id &&
            System.currentTimeMillis() - pre.third < 30 * 60_000L) {
            preResolved = null; preResolveForIndex = -1
            CrashLog.breadcrumb("pakai pre-resolve: ${track.title}")
            candidates = pre.second.candidates
            candidateIndex = pre.second.chosenIndex
            playCandidate(resumeMs)
            return
        }
        // URL hasil resolve lagu ini masih segar (<30 mnt)? Pakai lagi,
        // jangan resolve ulang dari nol (penyumbang loading putar ulang).
        resolvedCache[track.id]?.let { (resolved, at) ->
            if (System.currentTimeMillis() - at < 30 * 60_000L) {
                CrashLog.breadcrumb("pakai cache URL: ${track.title}")
                candidates = resolved.candidates
                candidateIndex = resolved.chosenIndex
                playCandidate(resumeMs)
                return
            }
            resolvedCache.remove(track.id)
        }
        CrashLog.breadcrumb("resolve langsung (tanpa pre-resolve): ${track.title}")
        loadJob = scope.launch { resolveAndPlay(gen, resumeMs) }
    }

    private fun playCandidate(resumeMs: Long = 0L) {
        val track = currentTrack ?: return
        val format = candidates.getOrNull(candidateIndex) ?: return
        val c = controller ?: return
        PlaybackService.currentUserAgent = format.userAgent
        c.volume = 1f
        val item = MediaItem.Builder()
            .setUri(if (format.url.startsWith("/"))
                Uri.fromFile(File(format.url)) else Uri.parse(format.url))
            .setMediaId("${track.id}|$generation|$candidateIndex")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .apply { track.artworkUrl?.let { setArtworkUri(Uri.parse(it)) } }
                    .build()
            )
            .build()
        c.setMediaItem(item)
        c.prepare()
        if (resumeMs > 1_000) c.seekTo(resumeMs)
        c.play()
        // Badge selalu format kandidat yang benar-benar diserahkan ke player.
        _state.value = _state.value.copy(isLoading = false, format = format, error = null)
        updateWidget()
        cacheInBackground(track, format)
    }

    /** 1.2.1: lagu yang berhasil diputar di-cache ke file lokal di
     *  latar (hanya jaringan tak bermeter/WiFi agar tidak menghabiskan
     *  kuota data boss; maks 30 file LRU). Putar berikutnya lagu yang
     *  sama jalan offline walau server sedang menolak stream. */
    private fun cacheInBackground(track: Track, format: StreamFormat) {
        if (!format.url.startsWith("http")) return
        if (LibraryStore.downloadFile(track.id) != null ||
            LibraryStore.cacheFile(track.id) != null) return
        if (!cachingIds.add(track.id)) return
        scope.launch {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as? ConnectivityManager
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                val unmetered = caps?.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
                if (!unmetered) return@launch
                val target = LibraryStore.cacheTarget(track.id)
                val tmp = File(target.parentFile, track.id + ".part")
                withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(format.url)
                        .header("User-Agent", format.userAgent).build()
                    InnerTube.httpClient.newCall(req).execute().use { resp ->
                        check(resp.isSuccessful) { "HTTP ${resp.code}" }
                        tmp.outputStream().use { out ->
                            resp.body!!.byteStream().copyTo(out)
                        }
                    }
                    check(tmp.length() > 0) { "file kosong" }
                    tmp.renameTo(target)
                    target.setLastModified(System.currentTimeMillis())
                }
                LibraryStore.pruneCache(30)
                InnerTube.addDiagnostic("Cache offline siap: ${track.title}")
            } catch (e: Exception) {
                InnerTube.addDiagnostic("Cache offline gagal ${track.title}: ${e.message}")
            } finally {
                cachingIds.remove(track.id)
            }
        }
    }

    fun toggle() {
        if (_state.value.waitingForNetwork) {
            // Boss menekan jeda saat menunggu jaringan: batalkan retry.
            loadJob?.cancel()
            _state.value = _state.value.copy(isLoading = false,
                waitingForNetwork = false)
            controller?.pause()
            return
        }
        val c = controller
        if (c == null) {
            InnerTube.addDiagnostic("Toggle: controller belum terhubung, menyambung ulang")
            connect()
            return
        }
        InnerTube.addDiagnostic(
            "Toggle: state=${_state.value.playbackState} playWhenReady=${c.playWhenReady}")
        when {
            c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED -> {
                // Player macet/kosong (termasuk antrean yang baru
                // dipulihkan): muat ulang lagu aktif; IDLE lanjut dari
                // posisi tersimpan, ENDED dari awal.
                val idx = _state.value.index
                if (idx >= 0) playIndex(idx,
                    if (c.playbackState == Player.STATE_IDLE)
                        _positionMs.value else 0L)
            }
            c.playWhenReady -> c.pause()
            else -> c.play()
        }
    }

    fun clearError() { _state.value = _state.value.copy(error = null) }

    /** Coba lagi dari dialog error: resolve ulang lagu aktif dari nol
     *  (client alternatif -> sesi segar -> format lebih rendah). */
    fun retry() {
        clearError()
        val idx = _state.value.index
        if (idx < 0) return
        // Coba lagi = benar-benar sesi segar, bukan resolve ulang
        // dengan visitorData yang sama yang baru saja ditolak.
        _state.value.queue.getOrNull(idx)?.let {
            failedTrackIds.remove(it.id); resolvedCache.remove(it.id)
        }
        consecutiveAutoFailures = 0
        _state.value = _state.value.copy(isLoading = true)
        loadJob?.cancel()
        loadJob = scope.launch {
            runCatching { InnerTube.refreshSession() }
            playIndex(idx)
        }
    }

    @Volatile private var opusDecoderChecked: Boolean? = null
    private fun hasOpusDecoder(): Boolean {
        opusDecoderChecked?.let { return it }
        val found = try {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any {
                    it.equals("audio/opus", ignoreCase = true)
                }
            }
        } catch (e: Exception) { true }
        opusDecoderChecked = found
        return found
    }

    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        // Antrean pulihan belum dimuat ke player: posisi tetap dicatat
        // agar play berikutnya lanjut dari titik ini.
        if (controller == null ||
            controller?.playbackState == Player.STATE_IDLE) {
            _positionMs.value = ms.coerceAtLeast(0L)
            persistQueue()
        }
    }

    /** Lagu gagal total setelah semua lapisan resolve habis: tandai
     *  lagu ini gagal sesi ini, beri pemberitahuan kecil, lalu lewati
     *  ke lagu berikutnya (maks 3 beruntun) — berlaku juga untuk
     *  putar manual selama antrean punya lagu berikutnya, bukan
     *  langsung dialog (permintaan boss 21 Des). Dialog hanya bila
     *  tidak ada lagu berikutnya / 3 beruntun gagal. */
    private fun skipFailedAutoTrack(gen: Int, reason: String): Boolean {
        if (gen != generation) return false
        val s = _state.value
        val hasNext = s.queue.size > 1 &&
            (s.index + 1 < s.queue.size || s.autoplay || s.shuffle)
        if (!hasNext) return false
        currentTrack?.let { failedTrackIds.add(it.id) }
        consecutiveAutoFailures++
        if (consecutiveAutoFailures > 3) {
            CrashLog.breadcrumb("menyerah setelah 3 gagal beruntun: $reason")
            return false
        }
        CrashLog.breadcrumb(
            "gagal (${consecutiveAutoFailures}/3) lewati lagu: $reason")
        _state.value = _state.value.copy(
            notice = "\"${currentTrack?.title ?: "Lagu ini"}\" belum bisa " +
                "diputar, lanjut lagu berikutnya")
        loadJob?.cancel()
        loadJob = scope.launch {
            delay(1_500)
            runCatching { InnerTube.refreshSession() }
            if (gen == generation) next(auto = true)
        }
        return true
    }

    fun clearNotice() { _state.value = _state.value.copy(notice = null) }

    fun next(auto: Boolean = false) {
        CrashLog.breadcrumb("next auto=$auto")
        val s = _state.value
        if (s.queue.isEmpty()) return
        autoAdvance = auto
        if (!auto) consecutiveAutoFailures = 0
        val target = if (s.shuffle && s.queue.size > 1 &&
                !(auto && s.repeat == RepeatMode.ONE)) peekShuffleNext()
            else QueueLogic.nextIndex(s.queue.size, s.index, auto,
                s.repeat, shuffle = false, shuffleTarget = null)
        if (target == null) {
            // Autoplay: antrean habis bukan berhenti — ambil radio dulu.
            if (auto && s.autoplay && s.repeat == RepeatMode.OFF &&
                !s.sleepAtTrackEnd && s.current != null) {
                holdWakeLock()
                val seed = s.current!!
                val fromIndex = s.index
                radioJob?.cancel()
                radioJob = scope.launch {
                    val fetched = runCatching { InnerTube.radioTracks(seed) }
                        .getOrDefault(emptyList())
                    val cur = _state.value
                    if (cur.index != fromIndex) return@launch
                    val known = cur.queue.map { it.id }.toSet() +
                        recentPlayedIds.toSet() + failedTrackIds
                    val fresh = QueueLogic.filterRadio(
                        fetched.filterNot { LibraryStore.isBlocked(it) }, known)
                    if (fresh.isEmpty()) {
                        CrashLog.breadcrumb("auto-next: radio kosong, berhenti")
                        releaseWakeLock(); return@launch
                    }
                    _state.value = cur.copy(queue = cur.queue + fresh)
                    if (cur.shuffle) shuffleBag.addAll(
                        QueueLogic.shuffledOrder(fresh.size, -1)
                            .map { it + cur.queue.size })
                    persistQueue()
                    CrashLog.breadcrumb("auto-next radio: lanjut ${fresh.first().title}")
                    playIndex(cur.queue.size, direction = 1)
                }
                return
            }
            CrashLog.breadcrumb("auto-next: akhir antrean, berhenti sah")
            releaseWakeLock()
            return
        }
        playIndex(target, direction = 1)
    }

    fun previous() {
        val c = controller
        if (c != null && c.currentPosition > 3000) { c.seekTo(0); return }
        val s = _state.value
        if (s.queue.isEmpty()) return
        if (s.shuffle && s.queue.size > 1) {
            // Balik mengikuti riwayat siklus; lagu aktif kembali ke
            // depan kantong agar next mengulang urutan yang sama.
            val prev = shuffleHistory.removeLastOrNull()
            if (prev == null || prev !in s.queue.indices) {
                c?.seekTo(0); _positionMs.value = 0L; return
            }
            if (s.index >= 0 && s.index !in shuffleBag)
                shuffleBag.add(0, s.index)
            playIndex(prev, direction = -1)
            return
        }
        val prev = if (s.index - 1 >= 0) s.index - 1 else s.queue.lastIndex
        playIndex(prev, direction = -1)
    }

    init {
        // Pulihkan antrean sesi lalu dalam keadaan JEDA: lagu aktif
        // tampil di mini player pada posisi tersimpan, tidak bunyi
        // sendiri — boss menekan play untuk lanjut (toggle IDLE).
        runCatching { LibraryStore.loadQueue() }.getOrNull()
            ?.takeIf { it.tracks.isNotEmpty() }?.let { saved ->
                val idx = saved.index.coerceIn(0, saved.tracks.lastIndex)
                val track = saved.tracks[idx]
                currentTrack = track
                _positionMs.value = saved.positionMs.coerceAtLeast(0L)
                if (saved.shuffle) shuffleBag.addAll(
                    QueueLogic.shuffledOrder(saved.tracks.size, idx).drop(1))
                _state.value = _state.value.copy(
                    queue = saved.tracks, index = idx,
                    contextLabel = saved.contextLabel,
                    shuffle = saved.shuffle,
                    repeat = runCatching {
                        RepeatMode.valueOf(saved.repeatName)
                    }.getOrDefault(RepeatMode.OFF),
                    isPlaying = false, playWhenReady = false,
                    positionMs = _positionMs.value,
                    durationMs = track.durationMs,
                    autoplay = Prefs.autoplay)
                CrashLog.breadcrumb(
                    "antrean dipulihkan: ${saved.tracks.size} lagu, jeda di ${track.title}")
            }
    }

    companion object {
        @Volatile private var holder: PlayerController? = null

        /** Satu controller untuk seumur app: rotasi/recreate activity
         *  tidak lagi menumpuk ticker + listener player baru tiap kali
         *  (kebocoran yang ikut memberatkan sesi panjang). */
        fun get(context: Context): PlayerController =
            holder ?: PlayerController(context.applicationContext).also { holder = it }
    }
}
