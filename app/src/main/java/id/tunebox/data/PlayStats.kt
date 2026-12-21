package id.tunebox.data

/** Satu kejadian putar untuk statistik lokal + playlist pintar. */
data class PlayEvent(
    val trackId: String,
    val title: String,
    val artist: String,
    val atMs: Long,
)

data class WeeklyStats(
    val totalPlays: Int,
    val topTracks: List<Pair<PlayEvent, Int>>,
    val topArtists: List<Pair<String, Int>>,
)

/** Logika murni statistik dengar (unit-testable, tanpa Android). */
object PlayStatsLogic {
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    fun weekly(events: List<PlayEvent>, nowMs: Long): WeeklyStats {
        val week = events.filter { it.atMs >= nowMs - WEEK_MS }
        val byTrack = week.groupBy { it.trackId }
            .map { (_, evs) -> evs.maxBy { it.atMs } to evs.size }
            .sortedByDescending { it.second }
        val byArtist = week.groupingBy { it.artist }.eachCount()
            .entries.map { it.key to it.value }
            .sortedByDescending { it.second }
        return WeeklyStats(week.size, byTrack.take(5), byArtist.take(5))
    }

    /** Urutan trackId paling sering diputar (semua waktu). */
    fun mostPlayedIds(events: List<PlayEvent>, limit: Int = 20): List<String> =
        events.groupingBy { it.trackId }.eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }.take(limit)
}
