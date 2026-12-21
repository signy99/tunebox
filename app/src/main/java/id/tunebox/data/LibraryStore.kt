package id.tunebox.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.Calendar

data class UserPlaylist(val name: String, val tracks: List<Track>)

/** Alias agar bisa diakses sebagai SavedQueue maupun LibraryStore.SavedQueue. */
typealias SavedQueue = LibraryStore.SavedQueue

/**
 * Logika murni perpustakaan (tanpa Android, unit-testable): urutan
 * Daily Mix, pilihan lagu kemarin, penggabungan backup, cek blokir.
 */
internal object LibraryMixLogic {

    /** Benih dari hari kalender lokal: sama sepanjang hari, ganti besok. */
    fun daySeed(year: Int, dayOfYear: Int): Long = year * 1000L + dayOfYear

    // SplitMix64 atas (benih hari, id lagu): deterministik lintas proses
    // dan versi Kotlin, tidak bergantung urutan masukan.
    private fun mixHash(seed: Long, id: String): Long {
        var z = seed + id.hashCode().toLong() * -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    /** Dedupe per id lalu urut acak deterministik menurut benih hari. */
    fun dailyMix(pool: List<Track>, seed: Long, limit: Int = 25): List<Track> =
        pool.filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedWith(compareBy<Track> { mixHash(seed, it.id) }.thenBy { it.id })
            .take(limit)

    /**
     * Kejadian putar dalam [startMs, endMs), dedupe per lagu, urutan
     * terakhir diputar paling depan.
     */
    fun yesterdayEvents(
        events: List<PlayEvent>, startMs: Long, endMs: Long, limit: Int = 25,
    ): List<PlayEvent> =
        events.filter { it.trackId.isNotBlank() && it.atMs >= startMs && it.atMs < endMs }
            .sortedByDescending { it.atMs }
            .distinctBy { it.trackId }
            .take(limit)

    /** Gabung tanpa menghapus yang ada; duplikat id dibuang (yang lama menang). */
    fun mergeTracks(existing: List<Track>, imported: List<Track>): List<Track> =
        (existing + imported).filter { it.id.isNotBlank() }.distinctBy { it.id }

    /** Gabung kejadian putar, dedupe (lagu, waktu), urut waktu, batasi ekor. */
    fun mergePlayEvents(
        existing: List<PlayEvent>, imported: List<PlayEvent>, cap: Int = 500,
    ): List<PlayEvent> =
        (existing + imported)
            .filter { it.trackId.isNotBlank() }
            .distinctBy { it.trackId to it.atMs }
            .sortedBy { it.atMs }
            .takeLast(cap)

    fun isBlocked(track: Track, blockedIds: Set<String>, blockedArtists: Set<String>): Boolean =
        track.id in blockedIds || track.artist.trim().lowercase() in blockedArtists
}

/**
 * Perpustakaan lokal user: riwayat dengar, lagu favorit, playlist
 * buatan sendiri, dan metadata download offline. Semua tersimpan di
 * perangkat (SharedPreferences JSON), tanpa akun/server.
 */
object LibraryStore {
    private var sp: SharedPreferences? = null
    private var filesDir: File? = null

    // Cache in-memory (1.0.0): JSON tidak lagi di-parse dari
    // SharedPreferences tiap recompose (isFavorite dipanggil player).
    private val trackCache = mutableMapOf<String, List<Track>>()
    private var playlistCache: List<UserPlaylist>? = null

    fun init(context: Context) {
        if (sp == null) {
            sp = context.getSharedPreferences("tunebox_library", Context.MODE_PRIVATE)
            filesDir = context.filesDir
        }
    }

    // ---- serialisasi Track ----
    private fun trackJson(t: Track) = JSONObject().apply {
        put("id", t.id); put("title", t.title); put("artist", t.artist)
        t.artworkUrl?.let { put("art", it) }
        put("dur", t.durationMs)
        t.artistId?.let { put("aid", it) }
    }

    private fun trackFrom(o: JSONObject) = Track(
        id = o.optString("id"), title = o.optString("title"),
        artist = o.optString("artist"),
        artworkUrl = o.optString("art").ifEmpty { null },
        durationMs = o.optLong("dur"),
        artistId = o.optString("aid").ifEmpty { null },
    )

    private fun tracksJson(tracks: List<Track>): JSONArray {
        val arr = JSONArray()
        tracks.forEach { arr.put(trackJson(it)) }
        return arr
    }

    private fun tracksFrom(arr: JSONArray): List<Track> =
        (0 until arr.length()).map { trackFrom(arr.getJSONObject(it)) }

    @Synchronized
    private fun readTracks(key: String): List<Track> {
        trackCache[key]?.let { return it }
        val raw = sp?.getString(key, null) ?: return emptyList<Track>().also { trackCache[key] = it }
        val parsed = runCatching { tracksFrom(JSONArray(raw)) }.getOrDefault(emptyList())
        trackCache[key] = parsed
        return parsed
    }

    @Synchronized
    private fun writeTracks(key: String, tracks: List<Track>) {
        trackCache[key] = tracks
        sp?.edit()?.putString(key, tracksJson(tracks).toString())?.apply()
    }

    // ---- riwayat ----
    fun history(): List<Track> = readTracks("history")

    fun recordHistory(track: Track) {
        val updated = (listOf(track) + history().filter { it.id != track.id }).take(50)
        writeTracks("history", updated)
    }

    // ---- statistik dengar lokal (1.1.0) ----
    private var playEventCache: List<PlayEvent>? = null

    @Synchronized
    fun playEvents(): List<PlayEvent> {
        playEventCache?.let { return it }
        val raw = sp?.getString("play_events", null)
            ?: return emptyList<PlayEvent>().also { playEventCache = it }
        val parsed = runCatching { playEventsFrom(JSONArray(raw)) }.getOrDefault(emptyList())
        playEventCache = parsed
        return parsed
    }

    private fun playEventsFrom(arr: JSONArray): List<PlayEvent> =
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            PlayEvent(o.optString("id"), o.optString("title"),
                o.optString("artist"), o.optLong("at"))
        }

    private fun playEventsJson(events: List<PlayEvent>): JSONArray {
        val arr = JSONArray()
        events.forEach { e ->
            arr.put(JSONObject().put("id", e.trackId).put("title", e.title)
                .put("artist", e.artist).put("at", e.atMs))
        }
        return arr
    }

    @Synchronized
    private fun writePlayEvents(events: List<PlayEvent>) {
        playEventCache = events
        sp?.edit()?.putString("play_events", playEventsJson(events).toString())?.apply()
    }

    @Synchronized
    fun recordPlay(track: Track) {
        writePlayEvents((playEvents() + PlayEvent(track.id, track.title,
            track.artist, System.currentTimeMillis())).takeLast(500))
    }

    fun weeklyStats(nowMs: Long = System.currentTimeMillis()): WeeklyStats =
        PlayStatsLogic.weekly(playEvents(), nowMs)

    /** Playlist pintar: paling sering diputar (metadata dari riwayat/favorit). */
    fun mostPlayed(): List<Track> {
        val known = (history() + favorites()).associateBy { it.id }
        return PlayStatsLogic.mostPlayedIds(playEvents())
            .mapNotNull { known[it] }
    }

    // ---- favorit ----
    fun favorites(): List<Track> = readTracks("favorites")
    fun isFavorite(id: String): Boolean = favorites().any { it.id == id }

    /** @return true bila sekarang favorit. */
    fun toggleFavorite(track: Track): Boolean {
        val cur = favorites()
        return if (cur.any { it.id == track.id }) {
            writeTracks("favorites", cur.filter { it.id != track.id }); false
        } else {
            writeTracks("favorites", listOf(track) + cur); true
        }
    }

    // ---- playlist buatan sendiri ----
    @Synchronized
    fun playlists(): List<UserPlaylist> {
        playlistCache?.let { return it }
        val raw = sp?.getString("playlists", null)
            ?: return emptyList<UserPlaylist>().also { playlistCache = it }
        val parsed = runCatching { playlistsFrom(JSONArray(raw)) }.getOrDefault(emptyList())
        playlistCache = parsed
        return parsed
    }

    private fun playlistsFrom(arr: JSONArray): List<UserPlaylist> =
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val tracks = o.optJSONArray("tracks") ?: JSONArray()
            UserPlaylist(o.optString("name"), tracksFrom(tracks))
        }

    private fun playlistsJson(list: List<UserPlaylist>): JSONArray {
        val arr = JSONArray()
        list.forEach { pl ->
            arr.put(JSONObject().put("name", pl.name).put("tracks", tracksJson(pl.tracks)))
        }
        return arr
    }

    @Synchronized
    private fun writePlaylists(list: List<UserPlaylist>) {
        playlistCache = list
        sp?.edit()?.putString("playlists", playlistsJson(list).toString())?.apply()
    }

    fun createPlaylist(name: String) {
        if (name.isBlank() || playlists().any { it.name == name }) return
        writePlaylists(playlists() + UserPlaylist(name, emptyList()))
    }

    fun addToPlaylist(name: String, track: Track) {
        writePlaylists(playlists().map { pl ->
            if (pl.name == name && pl.tracks.none { it.id == track.id })
                pl.copy(tracks = pl.tracks + track) else pl
        })
    }

    fun deletePlaylist(name: String) =
        writePlaylists(playlists().filter { it.name != name })

    /** Simpan playlist; playlist bernama sama ditimpa di posisi semula. */
    @Synchronized
    fun savePlaylist(name: String, tracks: List<Track>) {
        if (name.isBlank()) return
        val clean = tracks.filter { it.id.isNotBlank() }.distinctBy { it.id }
        val cur = playlists()
        writePlaylists(
            if (cur.any { it.name == name })
                cur.map { if (it.name == name) UserPlaylist(name, clean) else it }
            else cur + UserPlaylist(name, clean)
        )
    }

    // ---- blokir lagu / artis ----
    private var blockedTrackCache: Set<String>? = null
    private var blockedArtistCache: Set<String>? = null

    @Synchronized
    // Id lagu peka huruf besar/kecil; hanya nama artis yang di-lowercase.
    private fun readBlocked(key: String, cache: Set<String>?, lowercase: Boolean): Set<String> {
        cache?.let { return it }
        val prefs = sp ?: return emptySet()
        val raw = prefs.getString(key, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val v = arr.optString(it).trim()
                if (lowercase) v.lowercase() else v
            }.filter { it.isNotEmpty() }.toSet()
        }.getOrDefault(emptySet())
    }

    @Synchronized
    private fun writeBlocked() {
        val prefs = sp ?: return
        val editor = prefs.edit()
        blockedTrackCache?.let { ids ->
            editor.putString("blocked_tracks", JSONArray(ids.toList()).toString())
        }
        blockedArtistCache?.let { names ->
            editor.putString("blocked_artists", JSONArray(names.toList()).toString())
        }
        editor.apply()
    }

    /** Id lagu yang diblokir user. */
    @Synchronized
    fun blockedTrackIds(): Set<String> =
        readBlocked("blocked_tracks", blockedTrackCache, lowercase = false)
            .also { if (sp != null) blockedTrackCache = it }

    /** Nama artis yang diblokir, selalu lowercase. */
    @Synchronized
    fun blockedArtists(): Set<String> =
        readBlocked("blocked_artists", blockedArtistCache, lowercase = true)
            .also { if (sp != null) blockedArtistCache = it }

    @Synchronized
    fun blockTrack(track: Track) {
        if (track.id.isBlank()) return
        blockedTrackCache = blockedTrackIds() + track.id
        writeBlocked()
    }

    @Synchronized
    fun blockArtist(artist: String) {
        val name = artist.trim().lowercase()
        if (name.isEmpty()) return
        blockedArtistCache = blockedArtists() + name
        writeBlocked()
    }

    fun isBlocked(track: Track): Boolean =
        LibraryMixLogic.isBlocked(track, blockedTrackIds(), blockedArtists())

    @Synchronized
    fun clearBlocked() {
        blockedTrackCache = emptySet()
        blockedArtistCache = emptySet()
        writeBlocked()
    }

    // ---- antrean tersimpan (resume setelah app ditutup) ----
    data class SavedQueue(
        val tracks: List<Track>,
        val index: Int,
        val contextLabel: String,
        val shuffle: Boolean,
        val repeatName: String,
        val positionMs: Long,
    )

    private var queueCache: SavedQueue? = null
    private var queueLoaded = false

    @Synchronized
    fun saveQueue(
        tracks: List<Track>, index: Int, contextLabel: String,
        shuffle: Boolean, repeatName: String, positionMs: Long,
    ) {
        val saved = SavedQueue(
            tracks = tracks,
            index = if (tracks.isEmpty()) 0 else index.coerceIn(0, tracks.lastIndex),
            contextLabel = contextLabel,
            shuffle = shuffle,
            repeatName = repeatName,
            positionMs = positionMs.coerceAtLeast(0L),
        )
        queueCache = saved
        queueLoaded = true
        val o = JSONObject()
            .put("tracks", tracksJson(saved.tracks))
            .put("index", saved.index)
            .put("contextLabel", saved.contextLabel)
            .put("shuffle", saved.shuffle)
            .put("repeatName", saved.repeatName)
            .put("positionMs", saved.positionMs)
        sp?.edit()?.putString("saved_queue", o.toString())?.apply()
    }

    /** Antrean terakhir, atau null bila belum ada / kosong / rusak. */
    @Synchronized
    fun loadQueue(): SavedQueue? {
        if (queueLoaded) return queueCache?.takeIf { it.tracks.isNotEmpty() }
        val prefs = sp ?: return null
        queueLoaded = true
        val raw = prefs.getString("saved_queue", null) ?: return null
        val parsed = runCatching {
            val o = JSONObject(raw)
            val tracks = tracksFrom(o.optJSONArray("tracks") ?: JSONArray())
            if (tracks.isEmpty()) null else SavedQueue(
                tracks = tracks,
                index = o.optInt("index", 0).coerceIn(0, tracks.lastIndex),
                contextLabel = o.optString("contextLabel"),
                shuffle = o.optBoolean("shuffle", false),
                repeatName = o.optString("repeatName"),
                positionMs = o.optLong("positionMs", 0L).coerceAtLeast(0L),
            )
        }.getOrNull()
        queueCache = parsed
        return parsed
    }

    // ---- backup: ekspor / impor (gabung, tidak menghapus yang ada) ----

    /** JSON backup: favorites, playlists, history, play_events, blocked. */
    @Synchronized
    fun exportBackup(): String = JSONObject()
        .put("version", 1)
        .put("favorites", tracksJson(favorites()))
        .put("playlists", playlistsJson(playlists()))
        .put("history", tracksJson(history()))
        .put("play_events", playEventsJson(playEvents()))
        .put("blocked", JSONObject()
            .put("tracks", JSONArray(blockedTrackIds().toList()))
            .put("artists", JSONArray(blockedArtists().toList())))
        .toString()

    private fun requiredArray(root: JSONObject, key: String): JSONArray? {
        if (!root.has(key) || root.isNull(key)) return null
        return root.optJSONArray(key) ?: throw JSONException("$key bukan array")
    }

    private fun stringsFrom(arr: JSONArray, lowercase: Boolean): Set<String> =
        (0 until arr.length()).map {
            val v = arr.optString(it).trim()
            if (lowercase) v.lowercase() else v
        }.filter { it.isNotEmpty() }.toSet()

    /**
     * Gabungkan backup ke perpustakaan saat ini (dedupe, data lama tidak
     * dihapus). @return false bila JSON rusak; dalam hal itu tidak ada
     * perubahan sama sekali (semua di-parse dulu sebelum ditulis).
     */
    @Synchronized
    fun importBackup(json: String): Boolean {
        val importedFavorites: List<Track>
        val importedHistory: List<Track>
        val importedPlaylists: List<UserPlaylist>
        val importedEvents: List<PlayEvent>
        val importedBlockedTracks: Set<String>
        val importedBlockedArtists: Set<String>
        try {
            val root = JSONObject(json)
            importedFavorites = requiredArray(root, "favorites")?.let { tracksFrom(it) }
                ?: emptyList()
            importedHistory = requiredArray(root, "history")?.let { tracksFrom(it) }
                ?: emptyList()
            importedPlaylists = requiredArray(root, "playlists")?.let { playlistsFrom(it) }
                ?: emptyList()
            importedEvents = requiredArray(root, "play_events")?.let { playEventsFrom(it) }
                ?: emptyList()

            var blockedTracks = emptySet<String>()
            var blockedArtists = emptySet<String>()
            when (val blocked = root.opt("blocked")) {
                is JSONObject -> {
                    blockedTracks = requiredArray(blocked, "tracks")
                        ?.let { stringsFrom(it, lowercase = false) } ?: emptySet()
                    blockedArtists = requiredArray(blocked, "artists")
                        ?.let { stringsFrom(it, lowercase = true) } ?: emptySet()
                }
                is JSONArray -> blockedTracks = stringsFrom(blocked, lowercase = false)
                null, JSONObject.NULL -> Unit
                else -> throw JSONException("blocked bukan objek/array")
            }
            // Bentuk alternatif kunci datar, bila backup dibuat versi lain.
            requiredArray(root, "blocked_tracks")?.let { blockedTracks += stringsFrom(it, lowercase = false) }
            requiredArray(root, "blocked_artists")?.let { blockedArtists += stringsFrom(it, lowercase = true) }
            importedBlockedTracks = blockedTracks
            importedBlockedArtists = blockedArtists
        } catch (e: JSONException) {
            return false
        }

        writeTracks("favorites",
            LibraryMixLogic.mergeTracks(favorites(), importedFavorites))
        writeTracks("history",
            LibraryMixLogic.mergeTracks(history(), importedHistory).take(50))

        val mergedPlaylists = playlists().toMutableList()
        importedPlaylists.forEach { imported ->
            if (imported.name.isBlank()) return@forEach
            val idx = mergedPlaylists.indexOfFirst { it.name == imported.name }
            if (idx >= 0) {
                mergedPlaylists[idx] = mergedPlaylists[idx].copy(
                    tracks = LibraryMixLogic.mergeTracks(
                        mergedPlaylists[idx].tracks, imported.tracks))
            } else {
                mergedPlaylists += UserPlaylist(imported.name,
                    LibraryMixLogic.mergeTracks(emptyList(), imported.tracks))
            }
        }
        writePlaylists(mergedPlaylists)

        writePlayEvents(LibraryMixLogic.mergePlayEvents(playEvents(), importedEvents))

        blockedTrackCache = blockedTrackIds() + importedBlockedTracks
        blockedArtistCache = blockedArtists() + importedBlockedArtists
        writeBlocked()
        return true
    }

    // ---- playlist pintar harian ----

    /**
     * Daily Mix: gabungan mostPlayed + favorites + history, dedupe,
     * lagu/artis terblokir dibuang, urutan deterministik yang berganti
     * tiap hari kalender, maks 25 lagu.
     */
    fun dailyMix(): List<Track> {
        val cal = Calendar.getInstance()
        val seed = LibraryMixLogic.daySeed(
            cal.get(Calendar.YEAR), cal.get(Calendar.DAY_OF_YEAR))
        val pool = (mostPlayed() + favorites() + history())
            .filter { !isBlocked(it) }
        return LibraryMixLogic.dailyMix(pool, seed)
    }

    /**
     * Lagu yang diputar kemarin (hari kalender lokal), dedupe urutan
     * terakhir diputar, maks 25. Metadata dari history/favorites;
     * bila tidak ada di keduanya, judul/artis dari kejadian putar.
     * Kosong bila kemarin tidak ada putaran.
     */
    fun yesterdayTracks(): List<Track> {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val yesterdayStart = cal.timeInMillis
        val known = (history() + favorites()).associateBy { it.id }
        return LibraryMixLogic.yesterdayEvents(playEvents(), yesterdayStart, todayStart)
            .map { e -> known[e.trackId] ?: Track(e.trackId, e.title, e.artist) }
    }

    // ---- download offline ----
    fun downloadFile(trackId: String): File? {
        val dir = filesDir ?: return null
        val f = File(File(dir, "downloads"), "$trackId.audio")
        return if (f.exists() && f.length() > 0) f else null
    }

    fun downloadTarget(trackId: String): File {
        val dir = File(filesDir, "downloads").apply { mkdirs() }
        return File(dir, "$trackId.audio")
    }

    fun downloads(): List<Track> =
        readTracks("downloads").filter { downloadFile(it.id) != null }

    fun recordDownload(track: Track) {
        val cur = readTracks("downloads").filter { it.id != track.id }
        writeTracks("downloads", listOf(track) + cur)
    }

    // ---- cache lagu pernah diputar (1.2.1, terpisah dari download
    // manual boss; LRU dibatasi jumlah file) ----
    fun cacheFile(trackId: String): File? {
        val dir = filesDir ?: return null
        val f = File(File(dir, "stream-cache"), "$trackId.audio")
        return if (f.exists() && f.length() > 0) f else null
    }

    fun cacheTarget(trackId: String): File {
        val dir = File(filesDir, "stream-cache").apply { mkdirs() }
        return File(dir, "$trackId.audio")
    }

    fun pruneCache(maxFiles: Int) {
        val dir = File(filesDir ?: return, "stream-cache")
        val files = dir.listFiles { f -> f.name.endsWith(".audio") }
            ?.sortedByDescending { it.lastModified() } ?: return
        files.drop(maxFiles).forEach { it.delete() }
    }

    fun removeDownload(trackId: String) {
        downloadFile(trackId)?.delete()
        writeTracks("downloads", readTracks("downloads").filter { it.id != trackId })
    }
}
