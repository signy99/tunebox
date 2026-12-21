package id.tunebox.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Klien InnerTube mode publik/guest (tanpa login, tanpa kredensial).
 *
 * Hanya meminta format yang dikembalikan server untuk sesi guest ini —
 * tidak ada bypass entitlement Premium. Player dicoba lewat beberapa
 * client resmi; yang pertama mengembalikan format audio ber-URL langsung
 * dipakai. Format ber-signatureCipher (perlu decipher) dilewati.
 */
object InnerTube {

    private const val SEARCH_KEY = "YOUR_YOUTUBE_INNERTUBE_API_KEY"
    private const val PLAYER_KEY = "YOUR_YOUTUBE_INNERTUBE_API_KEY"
    private const val SONGS_PARAMS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"

    /** Klien bersama: preflight DAN ExoPlayer memakai stack jaringan yang
     *  sama, agar URL stream yang lolos preflight tidak ditolak player
     *  karena jalur IP berbeda (IPv4 vs IPv6). */
    val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var visitorData: String? = null

    /** Serialkan baca/tulis visitorData: resolve, search, dan download
     *  bersamaan tidak lagi saling menggeser sesi (pemicu gate 403). */
    private val visitorMutex = Mutex()

    private suspend fun setVisitorData(v: String?) {
        if (v.isNullOrEmpty()) return
        visitorMutex.withLock { visitorData = v }
    }

    /** Eksekusi OkHttp yang BENAR-BENAR batal saat coroutine dibatalkan
     *  (call.cancel), bukan jalan terus sebagai request zombie. */
    private suspend fun executeCancellable(req: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.use {
                        val text = it.body?.string().orEmpty()
                        if (cont.isActive) cont.resume(it.code to text)
                    }
                }
            })
        }

    class InnerTubeException(message: String) : Exception(message)

    /** Diagnosis percobaan client terakhir, ditampilkan di Pengaturan. */
    @Volatile var lastDiagnostics: List<String> = emptyList()
        private set

    private suspend fun postJson(url: String, body: JSONObject, userAgent: String,
                         extraHeaders: Map<String, String> = emptyMap()): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("User-Agent", userAgent)
        if (url.contains("music.youtube.com")) builder.header("Origin", "https://music.youtube.com")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        val req = builder
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val (code, text) = executeCancellable(req)
        if (code !in 200..299) throw InnerTubeException("HTTP $code")
        return JSONObject(text)
    }

    private fun webRemixContext() = JSONObject().put(
        "client", JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.20241202.01.00")
            .put("hl", "id").put("gl", "ID")
            .apply { visitorData?.let { put("visitorData", it) } }
    )

    suspend fun search(query: String): List<Track> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("context", webRemixContext())
            .put("query", query)
            .put("params", SONGS_PARAMS)
        val json = postJson(
            "https://music.youtube.com/youtubei/v1/search?key=$SEARCH_KEY&prettyPrint=false",
            body,
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36",
        )
        setVisitorData(json.optJSONObject("responseContext")?.optString("visitorData"))
        val items = mutableListOf<JSONObject>()
        collectRenderers(json, items)
        items.mapNotNull { parseTrack(it) }.distinctBy { it.id }
    }

    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36"

    private suspend fun musicPost(endpoint: String, body: JSONObject): JSONObject {
        body.put("context", webRemixContext())
        val json = postJson(
            "https://music.youtube.com/youtubei/v1/$endpoint?key=$SEARCH_KEY&prettyPrint=false",
            body, WEB_UA)
        setVisitorData(json.optJSONObject("responseContext")?.optString("visitorData"))
        return json
    }

    /** Saran pencarian saat mengetik (terverifikasi VM 15 Des 2026). */
    suspend fun suggestions(input: String): List<String> = withContext(Dispatchers.IO) {
        if (input.isBlank()) return@withContext emptyList()
        val json = musicPost("music/get_search_suggestions",
            JSONObject().put("input", input))
        val out = mutableListOf<JSONObject>()
        collectNamed(json, "searchSuggestionRenderer", out)
        out.map { r ->
            val runs = r.optJSONObject("suggestion")?.optJSONArray("runs")
            buildString {
                for (i in 0 until (runs?.length() ?: 0))
                    append(runs?.optJSONObject(i)?.optString("text").orEmpty())
            }
        }.filter { it.isNotBlank() }.distinct()
    }

    /**
     * Pencarian berkelompok: Lagu (params khusus lagu, artis ter-parse rapi)
     * + Artis/Album/Playlist dari pencarian umum (pageType navigationEndpoint).
     */
    suspend fun searchGrouped(query: String): SearchResults = withContext(Dispatchers.IO) {
        val songs = runCatching { search(query) }.getOrDefault(emptyList())
        val json = musicPost("search", JSONObject().put("query", query))
        val items = mutableListOf<JSONObject>()
        collectRenderers(json, items)
        val artists = mutableListOf<Entity>()
        val albums = mutableListOf<Entity>()
        val playlists = mutableListOf<Entity>()
        // Kartu teratas (musicCardShelfRenderer) sering artis yang dicari.
        val cards = mutableListOf<JSONObject>()
        collectNamed(json, "musicCardShelfRenderer", cards)
        for (card in cards) {
            val titleRuns = card.optJSONObject("title")?.optJSONArray("runs")
            val name = titleRuns?.optJSONObject(0)?.optString("text").orEmpty()
            val be = titleRuns?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
            val page = be?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType").orEmpty()
            if (name.isNotEmpty() && page == "MUSIC_PAGE_TYPE_ARTIST") {
                artists.add(Entity(be!!.optString("browseId"), name,
                    runsOf(card.optJSONObject("subtitle")),
                    thumbUrl(card.optJSONObject("thumbnail")), EntityType.ARTIST))
            }
        }
        for (item in items) {
            val be = item.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint") ?: continue
            val page = be.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType").orEmpty()
            val type = when (page) {
                "MUSIC_PAGE_TYPE_ARTIST" -> EntityType.ARTIST
                "MUSIC_PAGE_TYPE_ALBUM" -> EntityType.ALBUM
                "MUSIC_PAGE_TYPE_PLAYLIST" -> EntityType.PLAYLIST
                else -> continue
            }
            val cols = item.optJSONArray("flexColumns") ?: continue
            val title = runsText(cols.optJSONObject(0)).trim()
            if (title.isEmpty()) continue
            val entity = Entity(be.optString("browseId"), title,
                runsText(cols.optJSONObject(1)),
                thumbUrl(item.optJSONObject("thumbnail")), type)
            when (type) {
                EntityType.ARTIST -> artists.add(entity)
                EntityType.ALBUM -> albums.add(entity)
                EntityType.PLAYLIST -> playlists.add(entity)
            }
        }
        SearchResults(
            songs = songs,
            artists = artists.distinctBy { it.id }.take(8),
            albums = albums.distinctBy { it.id }.take(10),
            playlists = playlists.distinctBy { it.id }.take(10),
        )
    }

    /**
     * Radio/up-next InnerTube (endpoint next, playlist RDAMVM<videoId>):
     * lagu relevan sesudah lagu seed — artis sama + lagu mirip.
     * Terverifikasi dari VM 21 Des 2026: HTTP 200, ~50 item panel.
     * Urutan: artis sama dulu, lalu terkait; seed sendiri dibuang.
     */
    suspend fun radioTracks(seed: Track): List<Track> = withContext(Dispatchers.IO) {
        val json = musicPost("next", JSONObject()
            .put("videoId", seed.id)
            .put("playlistId", "RDAMVM" + seed.id)
            .put("isAudioOnly", true)
            .put("enablePersistentPlaylistPanel", true)
            .put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL"))
        val items = mutableListOf<JSONObject>()
        collectNamed(json, "playlistPanelVideoRenderer", items)
        val tracks = items.mapNotNull { parsePanelTrack(it) }
            .filter { it.id != seed.id }
            .distinctBy { it.id }
        // Artis sama di depan (permintaan boss), sisanya lagu terkait.
        val (same, related) = tracks.partition {
            (seed.artistId != null && it.artistId == seed.artistId) ||
                it.artist.equals(seed.artist, ignoreCase = true)
        }
        (same + related).take(25)
    }

    private fun parsePanelTrack(item: JSONObject): Track? {
        val videoId = item.optString("videoId").takeIf { it.length == 11 }
            ?: findVideoId(item) ?: return null
        val title = runsOf(item.optJSONObject("title"))
        if (title.isEmpty()) return null
        val bylineRuns = item.optJSONObject("longBylineText")
            ?.optJSONArray("runs")
        var artist = ""
        var artistId: String? = null
        for (i in 0 until (bylineRuns?.length() ?: 0)) {
            val run = bylineRuns?.optJSONObject(i) ?: continue
            val be = run.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
            val page = be?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType").orEmpty()
            if (page == "MUSIC_PAGE_TYPE_ARTIST") {
                artist = run.optString("text")
                artistId = be?.optString("browseId")
                break
            }
        }
        if (artist.isEmpty()) artist = bylineRuns?.optJSONObject(0)
            ?.optString("text").orEmpty()
        val lengthText = runsOf(item.optJSONObject("lengthText"))
        val durationMs = if (lengthText.matches(durationRegex))
            parseDuration(lengthText.replace('.', ':')) else 0L
        val thumbs = item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val art = (0 until (thumbs?.length() ?: 0))
            .mapNotNull { thumbs?.optJSONObject(it) }
            .maxByOrNull { it.optInt("width") }?.optString("url")
            ?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
        return Track(videoId, title, artist, art, durationMs, artistId)
    }

    /** Halaman artis/band: header, lagu teratas, album/single/playlist/terkait. */
    suspend fun artistPage(browseId: String): ArtistPage = withContext(Dispatchers.IO) {
        val json = musicPost("browse", JSONObject().put("browseId", browseId))
        val headers = mutableListOf<JSONObject>()
        collectNamed(json, "musicImmersiveHeaderRenderer", headers)
        if (headers.isEmpty()) collectNamed(json, "musicVisualHeaderRenderer", headers)
        val header = headers.firstOrNull()
        val name = runsOf(header?.optJSONObject("title"))
        val desc = runsOf(header?.optJSONObject("description"))
        val art = thumbUrl(header?.optJSONObject("thumbnail"))
            ?.replace(Regex("=w\\d+-h\\d+"), "=w1200-h675")
        val shelves = mutableListOf<JSONObject>()
        collectNamed(json, "musicShelfRenderer", shelves)
        val topSongs = shelves.firstOrNull()?.optJSONArray("contents")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optJSONObject("musicResponsiveListItemRenderer")
                    ?.let { parseTrack(it, fallbackArtist = name, fallbackArtistId = browseId) }
            }
        } ?: emptyList()
        val carousels = mutableListOf<JSONObject>()
        collectNamed(json, "musicCarouselShelfRenderer", carousels)
        val sections = carousels.mapNotNull { car ->
            val title = runsOf(car.optJSONObject("header")
                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                ?.optJSONObject("title"))
            val contents = car.optJSONArray("contents") ?: return@mapNotNull null
            val entities = (0 until contents.length()).mapNotNull { i ->
                contents.optJSONObject(i)?.optJSONObject("musicTwoRowItemRenderer")
                    ?.let { parseTwoRow(it) }
            }.distinctBy { it.id }
            if (title.isEmpty() || entities.isEmpty()) null
            else EntitySection(title, entities)
        }
        ArtistPage(browseId, name.ifEmpty { "Artis" }, desc, art,
            topSongs.distinctBy { it.id }, sections)
    }

    /** Halaman album/playlist: header + daftar lagu berurutan. */
    suspend fun collectionPage(browseId: String): CollectionPage = withContext(Dispatchers.IO) {
        val json = musicPost("browse", JSONObject().put("browseId", browseId))
        val headers = mutableListOf<JSONObject>()
        collectNamed(json, "musicResponsiveHeaderRenderer", headers)
        val header = headers.firstOrNull()
        val title = runsOf(header?.optJSONObject("title"))
        val subtitle = listOf(runsOf(header?.optJSONObject("subtitle")),
            runsOf(header?.optJSONObject("secondSubtitle")))
            .filter { it.isNotEmpty() }.joinToString(" • ")
        val straplineRuns = header?.optJSONObject("straplineTextOne")?.optJSONArray("runs")
        val artist = straplineRuns?.optJSONObject(0)?.optString("text").orEmpty()
        val artistId = straplineRuns?.optJSONObject(0)
            ?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            ?.optString("browseId")
        val art = thumbUrl(header?.optJSONObject("thumbnail"))
        val shelves = mutableListOf<JSONObject>()
        collectNamed(json, "musicPlaylistShelfRenderer", shelves)
        if (shelves.isEmpty()) collectNamed(json, "musicShelfRenderer", shelves)
        val tracks = shelves.flatMap { shelf ->
            val arr = shelf.optJSONArray("contents") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optJSONObject("musicResponsiveListItemRenderer")
                    ?.let { parseTrack(it, fallbackArtist = artist,
                        fallbackArt = art, fallbackArtistId = artistId) }
            }
        }.distinctBy { it.id }
        CollectionPage(browseId, title.ifEmpty { "Album" }, subtitle,
            artist, artistId, art, tracks)
    }

    private fun parseTwoRow(item: JSONObject): Entity? {
        val be = item.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint") ?: return null
        val page = be.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType").orEmpty()
        val type = when (page) {
            "MUSIC_PAGE_TYPE_ARTIST" -> EntityType.ARTIST
            "MUSIC_PAGE_TYPE_ALBUM" -> EntityType.ALBUM
            "MUSIC_PAGE_TYPE_PLAYLIST" -> EntityType.PLAYLIST
            else -> return null
        }
        val title = runsOf(item.optJSONObject("title")).trim()
        if (title.isEmpty()) return null
        return Entity(be.optString("browseId"), title,
            runsOf(item.optJSONObject("subtitle")),
            thumbUrl(item.optJSONObject("thumbnailRenderer")), type)
    }

    private fun runsOf(textObj: JSONObject?): String {
        val runs = textObj?.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length())
                append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }.trim()
    }

    private fun collectNamed(node: Any?, key: String, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject(key)?.let { out.add(it) }
                val keys = node.keys()
                while (keys.hasNext()) collectNamed(node.opt(keys.next()), key, out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectNamed(node.opt(i), key, out)
        }
    }

    private fun collectRenderers(node: Any?, out: MutableList<JSONObject>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("musicResponsiveListItemRenderer")?.let { out.add(it) }
                val keys = node.keys()
                while (keys.hasNext()) collectRenderers(node.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectRenderers(node.opt(i), out)
        }
    }

    private fun runsText(column: JSONObject?): String {
        val runs = column?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")?.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length()) append(runs.optJSONObject(i)?.optString("text").orEmpty())
        }
    }

    private val durationRegex = Regex("""\d+[:.]\d{2}([:.]\d{2})?""")
    private val typeWords = setOf("Lagu", "Video", "Album", "Single", "EP", "Playlist",
        "Artis", "Profil", "Episode", "Song")

    private fun thumbUrl(renderer: JSONObject?): String? {
        val thumbs = renderer?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: return null
        return (0 until thumbs.length()).mapNotNull { thumbs.optJSONObject(it) }
            .maxByOrNull { it.optInt("width") }?.optString("url")
            ?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")
    }

    /** browseId artis dari run subtitle yang punya navigationEndpoint. */
    private fun artistIdFrom(item: JSONObject): String? {
        val cols = item.optJSONArray("flexColumns") ?: return null
        for (c in 0 until cols.length()) {
            val runs = cols.optJSONObject(c)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")?.optJSONArray("runs") ?: continue
            for (i in 0 until runs.length()) {
                val be = runs.optJSONObject(i)?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint") ?: continue
                val page = be.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType").orEmpty()
                if (page == "MUSIC_PAGE_TYPE_ARTIST") return be.optString("browseId")
            }
        }
        return null
    }

    private fun parseTrack(item: JSONObject, fallbackArtist: String = "",
                           fallbackArt: String? = null,
                           fallbackArtistId: String? = null): Track? {
        val videoId = findVideoId(item) ?: return null
        val cols = item.optJSONArray("flexColumns") ?: return null
        val title = runsText(cols.optJSONObject(0)).trim()
        if (title.isEmpty()) return null
        val meta = runsText(cols.optJSONObject(1))
        val parts = meta.split("•").map { it.trim() }.filter { it.isNotEmpty() }
        val artist = parts.firstOrNull {
            it !in typeWords && !it.matches(durationRegex) &&
                !it.contains("pemutaran") && !it.contains("ditonton")
        } ?: fallbackArtist
        var durationMs = parts.lastOrNull { it.matches(durationRegex) }
            ?.let { parseDuration(it.replace('.', ':')) } ?: 0L
        if (durationMs == 0L) {
            val fixed = item.optJSONArray("fixedColumns")
            for (i in 0 until (fixed?.length() ?: 0)) {
                val t = fixed?.optJSONObject(i)
                    ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")
                    ?.optJSONObject(0)?.optString("text").orEmpty().trim()
                if (t.matches(durationRegex)) { durationMs = parseDuration(t.replace('.', ':')); break }
            }
        }
        val art = thumbUrl(item.optJSONObject("thumbnail")) ?: fallbackArt
        return Track(videoId, title, artist, art, durationMs,
            artistIdFrom(item) ?: fallbackArtistId)
    }

    private fun findVideoId(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("watchEndpoint")?.optString("videoId")
                    ?.takeIf { it.length == 11 }?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) findVideoId(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findVideoId(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun parseDuration(s: String): Long {
        val p = s.split(":").map { it.toLongOrNull() ?: 0L }
        return when (p.size) {
            2 -> (p[0] * 60 + p[1]) * 1000
            3 -> ((p[0] * 60 + p[1]) * 60 + p[2]) * 1000
            else -> 0L
        }
    }

    data class PlayerResult(val formats: List<StreamFormat>, val loudnessDb: Double?)

    private data class ClientSpec(val name: String, val clientId: String,
                                  val client: JSONObject, val ua: String, val host: String)

    // Urutan terbukti 15 Des 2026 (eksperimen VM, lagu "Suara" 4,6 MB):
    // IOS/ANDROID/ANDROID_VR -> player OK + Opus 251 direct, TAPI URL-nya
    // ter-gate PO token: Range kecil (<=1 MB dari awal) 206, sedangkan
    // open-ended Range (cara ExoPlayer) dan offset >1 MB -> HTTP 403.
    // Itu sebabnya preflight lama lolos tapi player selalu 403.
    // VISIONOS 1.02 -> OK dan URL bebas gate: open/mid/end range semua 206,
    // 3 MB pertama mengalir penuh. Jadi VISIONOS dicoba PERTAMA; client
    // lain tetap fallback (preflight open-ended menyaring yang ter-gate).
    private fun clients(): List<ClientSpec> {
        val vd = visitorData
        fun base(name: String, version: String, hl: String = "id", gl: String = "ID") = JSONObject()
            .put("clientName", name).put("clientVersion", version)
            .put("hl", hl).put("gl", gl)
            .apply { vd?.let { put("visitorData", it) } }
        return listOf(
            ClientSpec(
                "VISIONOS", "101",
                base("VISIONOS", "1.02")
                    .put("deviceModel", "RealityDevice14,1").put("osName", "visionOS")
                    .put("osVersion", "26.0.0.23M336"),
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
                "www.youtube.com",
            ),
            ClientSpec(
                "IOS", "5",
                base("IOS", "20.11.6")
                    .put("deviceModel", "iPhone16,2").put("osName", "iOS")
                    .put("osVersion", "18.3.2.22D82"),
                "com.google.ios.youtube/20.11.6 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)",
                "www.youtube.com",
            ),
            ClientSpec(
                "ANDROID", "3",
                base("ANDROID", "20.10.38")
                    .put("osName", "Android").put("osVersion", "14")
                    .put("androidSdkVersion", 34),
                "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                "www.youtube.com",
            ),
            ClientSpec(
                "ANDROID_VR", "28",
                base("ANDROID_VR", "1.65.10")
                    .put("deviceMake", "Oculus").put("deviceModel", "Quest 3")
                    .put("osName", "Android").put("osVersion", "12L"),
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "www.youtube.com",
            ),
            ClientSpec(
                "IOS_MUSIC", "26",
                base("IOS_MUSIC", "7.27.52", "id", "ID")
                    .put("deviceModel", "iPhone16,2").put("osName", "iOS")
                    .put("osVersion", "18.1.0.22B83"),
                "com.google.ios.youtubemusic/7.27.52 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X)",
                "music.youtube.com",
            ),
            ClientSpec(
                "ANDROID_MUSIC", "21",
                base("ANDROID_MUSIC", "7.27.52", "id", "ID")
                    .put("osName", "Android").put("osVersion", "14"),
                "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 14) gzip",
                "music.youtube.com",
            ),
        )
    }

    suspend fun playerFormats(videoId: String): PlayerResult = withContext(Dispatchers.IO) {
        val diagnostics = mutableListOf<String>()
        val allFormats = mutableListOf<StreamFormat>()
        var loudnessAll: Double? = null
        for (spec in clients()) {
            try {
                val body = JSONObject()
                    .put("context", JSONObject().put("client", spec.client))
                    .put("videoId", videoId)
                    .put("contentCheckOk", true)
                    .put("racyCheckOk", true)
                    .put(
                        "playbackContext", JSONObject().put(
                            "contentPlaybackContext",
                            JSONObject().put("html5Preference", "HTML5_PREF_WANTS")
                        )
                    )
                val headers = mutableMapOf(
                    "X-YouTube-Client-Name" to spec.clientId,
                    "X-YouTube-Client-Version" to spec.client.optString("clientVersion"),
                )
                visitorData?.let { headers["X-Goog-Visitor-Id"] = it }
                val json = postJson(
                    "https://${spec.host}/youtubei/v1/player?key=$PLAYER_KEY&prettyPrint=false",
                    body, spec.ua, headers,
                )
                // 1.3.1: visitorData TIDAK diadopsi dari respons player.
                // Sesi harus stabil selama resolve; visitorData hanya
                // diperbarui dari search/browse (satu sumber).
                val status = json.optJSONObject("playabilityStatus")
                val state = status?.optString("status").orEmpty()
                if (state != "OK") {
                    diagnostics.add("${spec.name}: $state ${status?.optString("reason").orEmpty()}".trim())
                    continue
                }
                val streaming = json.optJSONObject("streamingData") ?: continue
                val loudness = streaming.optJSONObject("audioConfig")?.optDouble("loudnessDb")
                    ?.takeIf { !it.isNaN() }
                val adaptive = streaming.optJSONArray("adaptiveFormats") ?: JSONArray()
                val formats = mutableListOf<StreamFormat>()
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val mime = f.optString("mimeType")
                    val url = f.optString("url")
                    if (!mime.startsWith("audio/") || url.isEmpty()) continue
                    formats.add(
                        StreamFormat(
                            itag = f.optInt("itag"),
                            mimeType = mime,
                            bitrateBps = f.optInt("bitrate"),
                            url = url,
                            loudnessDb = loudness,
                            clientName = spec.name,
                            userAgent = spec.ua,
                            sampleRateHz = f.optString("audioSampleRate")
                                .toIntOrNull() ?: 0,
                            channels = f.optInt("audioChannels"),
                        )
                    )
                }
                if (formats.isNotEmpty()) {
                    diagnostics.add("${spec.name}: OK, ${formats.size} format audio")
                    allFormats.addAll(formats)
                    if (loudnessAll == null) loudnessAll = loudness
                    // Lanjut ke client berikutnya: kandidat fallback bila
                    // fetch URL dari client ini ditolak (403 dsb).
                    continue
                }
                diagnostics.add("${spec.name}: OK tapi tanpa format audio ber-URL langsung")
            } catch (e: Exception) {
                diagnostics.add("${spec.name}: ${e.message}")
            }
        }
        lastDiagnostics = diagnostics.takeLast(80)
        if (allFormats.isNotEmpty()) return@withContext PlayerResult(allFormats, loudnessAll)
        throw InnerTubeException(diagnostics.joinToString(" | "))
    }

    /** Sesi segar: buang visitorData lama, ambil yang baru via search ringan.
     *  Gate 403 bersifat per sesi/IP/lagu (terbukti 15 Des 2026: lagu yang
     *  sama 403 di satu sesi, 206 di sesi berikutnya), jadi sesi baru
     *  sering membuka gate tanpa login/PO token. */
    suspend fun refreshSession() = withContext(Dispatchers.IO) {
        visitorMutex.withLock { visitorData = null }
        runCatching { search("musik indonesia") }
        addDiagnostic("Sesi segar: visitorData baru=${visitorData != null}")
    }

    data class ResolvedStream(val candidates: List<StreamFormat>, val chosenIndex: Int)

    /**
     * Resolve + preflight BERSISIPAN per client: client pertama yang
     * format terbaiknya lolos preflight open-ended langsung dipakai,
     * client lain tidak di-resolve sama sekali. Cara lama (resolve 6
     * client dulu, preflight belakangan) membuang banyak request,
     * menggeser visitorData berkali-kali, dan URL awal bisa basi/ter-gate
     * sebelum sempat diuji (regresi 0.7.0: semua preflight 403).
     * Bila semua client gagal, ulangi sekali dengan sesi segar.
     */
    suspend fun resolvePlayable(
        videoId: String,
        rank: (List<StreamFormat>) -> List<StreamFormat>,
        isTopTier: (StreamFormat) -> Boolean = { true },
    ): ResolvedStream = withContext(Dispatchers.IO) {
        val diagnostics = mutableListOf<String>()
        var fallback: ResolvedStream? = null

        // Uji satu client: resolve lalu preflight format teratasnya.
        // Mengembalikan ResolvedStream tier teratas yang lolos, atau
        // null (fallback non-top-tier dicatat lewat onFallback).
        // 1.4.0: PO token BotGuard. Mint content-bound (videoId) untuk
        // player request dan session-bound (visitorData) untuk pot= di
        // URL stream, pola NewPipe/Kopuz. Mint gagal -> null -> urutan
        // dan perilaku persis 1.3.1.
        val poContent = runCatching { PoTokenMinter.mint(videoId) }.getOrNull()
        val poSession = visitorData?.let {
            runCatching { PoTokenMinter.mint(it) }.getOrNull()
        }
        diagnostics.add(
            "PO token: content=${poContent != null} session=${poSession != null}")

        suspend fun tryClient(
            spec: ClientSpec, round: Int,
            onFallback: (ResolvedStream) -> Unit,
        ): ResolvedStream? {
            val formats = try {
                playerFormatsForClient(videoId, spec, diagnostics, poContent, poSession)
            } catch (e: Exception) {
                synchronized(diagnostics) {
                    diagnostics.add("${spec.name}: ${e.message}") }
                emptyList()
            }
            if (formats.isEmpty()) return null
            val ranked = rank(formats).distinctBy { it.itag }
            for ((i, fmt) in ranked.withIndex()) {
                val code = preflight(fmt)
                synchronized(diagnostics) { diagnostics.add(
                    "Preflight ${fmt.clientName} itag ${fmt.itag} ${fmt.badge}: HTTP $code") }
                if (code in 200..299) {
                    if (isTopTier(fmt)) return ResolvedStream(ranked, i)
                    onFallback(ResolvedStream(ranked, i))
                    return null // format lain client ini tier-nya lebih rendah
                }
                // Format ter-gate: format lain client sama hampir pasti
                // ikut ter-gate; putaran awal cukup 2 teratas, putaran
                // terakhir uji semua (turun format sampai bitrate kecil).
                if (round < 2 && i >= 1) break
            }
            return null
        }

        // 1.3.1: SEQUENTIAL dan hemat request. Cara 1.2.1/1.3.0
        // (race 5 client paralel + 3 putaran sesi segar, sampai ~18
        // request player + preflight per lagu, lalu auto-skip mengulang
        // untuk lagu berikutnya) terlihat seperti bot dan memicu gate
        // menyeluruh di IP boss 21 Des 2026: SEMUA lagu 403 beruntun.
        // Sekarang: VISIONOS dulu (satu-satunya client yang terbukti
        // bebas gate PO-token di VM), lalu client lain satu per satu,
        // berhenti di yang pertama lolos. Bila semua gagal, SATU kali
        // sesi segar dan ulangi VISIONOS saja. Total maks ~7 request
        // player per lagu, bukan ~18.
        suspend fun attemptSequential(specs: List<ClientSpec>, round: Int): ResolvedStream? {
            for (spec in specs) {
                val r = tryClient(spec, round) { fb ->
                    if (fallback == null) fallback = fb
                }
                if (r != null) return r
            }
            return null
        }

        val allSpecs = clients()
        // Dengan PO token, ANDROID_VR duluan: client yang terbukti
        // menerima content_pot di URL stream (Kopuz). Tanpa token,
        // VISIONOS tetap pertama seperti 1.3.1.
        val specs = if (poContent != null) {
            allSpecs.sortedBy { if (it.name == "ANDROID_VR") 0 else 1 }
        } else allSpecs
        var winner = attemptSequential(specs, 0)
        if (winner == null && fallback == null) {
            diagnostics.add("Semua client gagal — satu kali sesi segar, ulangi VISIONOS saja")
            lastDiagnostics = diagnostics.takeLast(80)
            refreshSession()
            // Bangun ulang spec: clients() menangkap visitorData saat
            // dibuat, spec lama masih membawa sesi sebelum refresh.
            winner = attemptSequential(
                clients().filter { it.name == "VISIONOS" }, 1)
        }
        if (winner != null) {
            val fmt = winner.candidates[winner.chosenIndex]
            diagnostics.add("Format terpilih: ${fmt.clientName} itag ${fmt.itag} ${fmt.badge}")
            lastDiagnostics = diagnostics.takeLast(80)
            return@withContext winner
        }
        fallback?.let {
            val fmt = it.candidates[it.chosenIndex]
            diagnostics.add(
                "Format terpilih (fallback, tier teratas tidak tersedia): " +
                    "${fmt.clientName} itag ${fmt.itag} ${fmt.badge}")
            lastDiagnostics = diagnostics.takeLast(80)
            return@withContext it
        }
        lastDiagnostics = diagnostics.takeLast(80)
        throw InnerTubeException(
            "Semua URL stream ditolak server — lihat Pengaturan > Diagnosis")
    }

    private suspend fun playerFormatsForClient(
        videoId: String, spec: ClientSpec, diagnostics: MutableList<String>,
        poContent: String? = null, poSession: String? = null,
    ): List<StreamFormat> {
        val body = JSONObject()
            .put("context", JSONObject().put("client", spec.client))
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put("playbackContext", JSONObject().put(
                "contentPlaybackContext",
                JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
        // PO token content-bound di player request. Hanya untuk client
        // yang menerima token BotGuard web; client native iOS/Android
        // memakai attestation platform sendiri (DroidGuard/iOSGuard),
        // token web di sana tidak diterima.
        if (poContent != null && spec.name in setOf("ANDROID_VR", "VISIONOS")) {
            body.put("serviceIntegrityDimensions",
                JSONObject().put("poToken", poContent))
        }
        val headers = mutableMapOf(
            "X-YouTube-Client-Name" to spec.clientId,
            "X-YouTube-Client-Version" to spec.client.optString("clientVersion"),
        )
        visitorData?.let { headers["X-Goog-Visitor-Id"] = it }
        val json = postJson(
            "https://${spec.host}/youtubei/v1/player?key=$PLAYER_KEY&prettyPrint=false",
            body, spec.ua, headers)
        val status = json.optJSONObject("playabilityStatus")
        val state = status?.optString("status").orEmpty()
        if (state != "OK") {
            diagnostics.add("${spec.name}: $state ${status?.optString("reason").orEmpty()}".trim())
            return emptyList()
        }
        val streaming = json.optJSONObject("streamingData") ?: return emptyList()
        val loudness = streaming.optJSONObject("audioConfig")?.optDouble("loudnessDb")
            ?.takeIf { !it.isNaN() }
        val adaptive = streaming.optJSONArray("adaptiveFormats") ?: JSONArray()
        val formats = mutableListOf<StreamFormat>()
        // Session-bound PO token sebagai pot= di URL stream ANDROID_VR:
        // tanpa ini range dalam/seek ditolak 403 (Kopuz). Fallback ke
        // content token bila visitorData belum ada saat mint.
        val pot = if (spec.name == "ANDROID_VR") poSession ?: poContent else null
        for (i in 0 until adaptive.length()) {
            val f = adaptive.optJSONObject(i) ?: continue
            val mime = f.optString("mimeType"); var url = f.optString("url")
            if (!mime.startsWith("audio/") || url.isEmpty()) continue
            if (pot != null && !url.contains("pot=")) {
                url += (if (url.contains("?")) "&pot=" else "?pot=") +
                    pot.replace("=", "%3D")
            }
            formats.add(StreamFormat(f.optInt("itag"), mime, f.optInt("bitrate"),
                url, loudness, spec.name, spec.ua,
                sampleRateHz = f.optString("audioSampleRate").toIntOrNull() ?: 0,
                channels = f.optInt("audioChannels")))
        }
        diagnostics.add(
            if (formats.isEmpty()) "${spec.name}: OK tapi tanpa format audio ber-URL langsung"
            else "${spec.name}: OK, ${formats.size} format audio")
        return formats
    }

    /**
     * Uji fetch URL stream persis cara ExoPlayer: open-ended Range.
     * URL ter-gate PO token lolos Range kecil tapi 403 di open-ended,
     * jadi preflight lama (0-1023) memberi rasa aman palsu.
     * Mengembalikan kode HTTP; 200/206 = URL bisa diputar.
     */
    suspend fun preflight(format: StreamFormat): Int = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(format.url)
                .header("User-Agent", format.userAgent)
                .header("Range", "bytes=0-")
                .build()
            // Cancellable: batalkan preflight ikut membatalkan request.
            suspendCancellableCoroutine { cont ->
                val call = httpClient.newCall(req)
                // 1.2.1: preflight tidak boleh menggantung sampai
                // timeout baca 20 dtk — itu penyumbang loading putar
                // pertama ~30 dtk saat client pertama ter-gate.
                // 5 dtk cukup untuk vonis 206/403 di jaringan seluler.
                call.timeout().timeout(5, TimeUnit.SECONDS)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        if (cont.isActive) cont.resume(-1)
                    }
                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        response.use {
                            runCatching { it.body?.byteStream()?.read(ByteArray(1024)) }
                            if (cont.isActive) cont.resume(it.code)
                        }
                    }
                })
            }
        } catch (e: Exception) { -1 }
    }

    fun addDiagnostic(line: String) {
        // Dibatasi: daftar diagnosis tidak boleh tumbuh tanpa batas
        // selama sesi panjang (memori + render Pengaturan).
        lastDiagnostics = (lastDiagnostics + line).takeLast(80)
    }
}
