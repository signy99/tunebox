package id.tunebox.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

data class LyricLine(val timeMs: Long, val text: String)

data class LyricsResult(
    val lines: List<LyricLine>,
    /** true = sinkron per baris (LRC bertimestamp), false = teks biasa. */
    val synced: Boolean,
)

/**
 * Lirik dari LRCLIB (basis data lirik terbuka): baris bertimestamp
 * (syncedLyrics) bila tersedia, kalau tidak teks biasa (plainLyrics).
 * Terverifikasi dari VM 15 Des 2026 (Banda Neira — Sampai Jadi Debu).
 */
object Lyrics {
    private val cache = mutableMapOf<String, LyricsResult?>()

    suspend fun fetch(track: Track): LyricsResult? = withContext(Dispatchers.IO) {
        cache[track.id]?.let { return@withContext it }
        val result = runCatching {
            val artist = URLEncoder.encode(track.artist, "UTF-8")
            val title = URLEncoder.encode(track.title, "UTF-8")
            val req = Request.Builder()
                .url("https://lrclib.net/api/get?artist_name=$artist&track_name=$title")
                .header("User-Agent", "Tunebox/0.9.0 (personal music player)")
                .build()
            InnerTube.httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                val synced = json.optString("syncedLyrics")
                val plain = json.optString("plainLyrics")
                when {
                    synced.isNotBlank() -> LyricsResult(parseLrc(synced), synced = true)
                    plain.isNotBlank() -> LyricsResult(
                        plain.lines().filter { it.isNotBlank() }
                            .map { LyricLine(0L, it.trim()) },
                        synced = false,
                    )
                    else -> null
                }
            }
        }.getOrNull()
        if (cache.size >= 20) cache.remove(cache.keys.first())
        cache[track.id] = result
        result
    }

    /** Parse format LRC: "[mm:ss.xx] teks baris". */
    fun parseLrc(lrc: String): List<LyricLine> {
        val regex = Regex("""\[(\d+):(\d+)(?:[.:](\d+))?]""")
        val out = mutableListOf<LyricLine>()
        for (raw in lrc.lines()) {
            val matches = regex.findAll(raw).toList()
            if (matches.isEmpty()) continue
            val text = raw.replace(regex, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3].padEnd(3, '0').take(3)
                    .toLongOrNull() ?: 0L
                out += LyricLine((min * 60 + sec) * 1000 + frac, text)
            }
        }
        return out.sortedBy { it.timeMs }
    }
}
