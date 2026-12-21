package id.tunebox.data

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
    val artistId: String? = null,
)

enum class EntityType { ARTIST, ALBUM, PLAYLIST }

/** Artis/band, album, atau playlist dari hasil cari / halaman artis. */
data class Entity(
    val id: String,               // browseId (channelId / MPREb_… / VLPL…)
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String? = null,
    val type: EntityType,
)

data class SearchResults(
    val songs: List<Track> = emptyList(),
    val artists: List<Entity> = emptyList(),
    val albums: List<Entity> = emptyList(),
    val playlists: List<Entity> = emptyList(),
) {
    val isEmpty get() = songs.isEmpty() && artists.isEmpty() &&
        albums.isEmpty() && playlists.isEmpty()
}

data class EntitySection(val title: String, val entities: List<Entity>)

data class ArtistPage(
    val id: String,
    val name: String,
    val description: String = "",
    val artworkUrl: String? = null,
    val topSongs: List<Track> = emptyList(),
    val sections: List<EntitySection> = emptyList(),
)

/** Halaman album / playlist: cover + daftar lagu berurutan. */
data class CollectionPage(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val artist: String = "",
    val artistId: String? = null,
    val artworkUrl: String? = null,
    val tracks: List<Track> = emptyList(),
)

/** Satu format audio yang dikembalikan server untuk akun user. */
data class StreamFormat(
    val itag: Int,
    val mimeType: String,          // mis. audio/webm; codecs="opus"
    val bitrateBps: Int,
    val url: String,
    val loudnessDb: Double? = null,
    val clientName: String = "",
    val userAgent: String = "",
    val sampleRateHz: Int = 0,
    val channels: Int = 0,
) {
    val isOpus: Boolean get() = mimeType.contains("opus", ignoreCase = true)
    val isAac: Boolean get() = mimeType.contains("mp4a", ignoreCase = true) ||
        mimeType.contains("aac", ignoreCase = true)
    val codecLabel: String get() = when {
        mimeType.contains("offline") -> "File offline"
        isOpus -> "Opus"
        isAac -> "AAC"
        else -> mimeType.substringBefore(";").substringAfter("/")
    }
    val badge: String get() = when {
        mimeType.contains("offline") -> "OFFLINE"
        isOpus -> "OPUS ${bitrateBps / 1000} kbps"
        isAac -> "AAC ${bitrateBps / 1000} kbps"
        else -> "${bitrateBps / 1000} kbps"
    }
}
