package id.tunebox.player

import id.tunebox.data.StreamFormat

/**
 * Inti Tunebox: pilih format audio terbaik yang SAH untuk akun user.
 *
 * Hanya memilih dari daftar format yang dikembalikan server untuk akun
 * tersebut — tidak meminta/menebak format di luar entitlement (mis.
 * 256 kbps Premium untuk akun free). Prioritas: Opus bitrate tertinggi
 * (jalur YouTube umum: itag 251 ~160 kbps VBR, lebih jernih dari
 * AAC 128 itag 140), lalu AAC tertinggi, lalu sisanya.
 */
object AudioFormatSelector {

    fun select(formats: List<StreamFormat>): StreamFormat? {
        if (formats.isEmpty()) return null
        val audioOnly = formats.filter { it.mimeType.startsWith("audio/") }
        val pool = audioOnly.ifEmpty { formats }
        return pool.maxWithOrNull(
            compareBy<StreamFormat> { codecRank(it) }.thenBy { it.bitrateBps }
        )
    }

    /** Semua format terurut terbaik -> terburuk, untuk fallback berurutan. */
    fun ranked(formats: List<StreamFormat>, preferAac: Boolean = false,
               dataSaver: Boolean = false): List<StreamFormat> =
        formats.filter { it.mimeType.startsWith("audio/") }
            .ifEmpty { formats }
            .sortedWith(compareByDescending<StreamFormat> {
                    codecRank(it, preferAac, dataSaver) }
                .thenByDescending { it.bitrateBps })

    /** Tier teratas sesuai preferensi: Opus >=120k (default) atau
     *  AAC >=100k bila user memilih AAC. Di bawah ini = fallback. */
    fun isTopTier(f: StreamFormat, preferAac: Boolean = false,
                  dataSaver: Boolean = false): Boolean = when {
        // Hemat data: Opus ~50-90 kbps adalah target, bukan fallback.
        dataSaver -> f.isOpus && f.bitrateBps in 40_000..95_000
        preferAac -> f.isAac && f.bitrateBps >= 100_000
        else -> f.isOpus && f.bitrateBps >= 120_000
    }

    private fun codecRank(f: StreamFormat, preferAac: Boolean = false,
                          dataSaver: Boolean = false): Int = when {
        // Hemat data (seluler): Opus rendah > AAC rendah > Opus menengah
        // > sisanya; Opus 160 turun ke belakang agar kuota irit.
        dataSaver && f.isOpus && f.bitrateBps in 40_000..95_000 -> 6
        dataSaver && f.isAac && f.bitrateBps <= 80_000 -> 5
        dataSaver && f.isOpus && f.bitrateBps < 120_000 -> 4
        dataSaver && f.isAac -> 3
        dataSaver && f.isOpus -> 2
        dataSaver -> 1
        // Preferensi user AAC dulu: AAC tinggi di atas Opus tinggi.
        preferAac && f.isAac && f.bitrateBps >= 100_000 -> 5
        preferAac && f.isOpus && f.bitrateBps >= 120_000 -> 4
        // Tier menurun ketat: Opus tinggi > AAC tinggi > Opus menengah
        // > AAC rendah > Opus sangat rendah. AAC 50 tidak boleh lagi
        // mengalahkan Opus 70 hanya karena codec-nya AAC.
        f.isOpus && f.bitrateBps >= 120_000 -> 4
        f.isAac && f.bitrateBps >= 100_000 -> 3
        f.isOpus && f.bitrateBps >= 55_000 -> 2
        f.isAac -> 1
        f.isOpus -> 0
        else -> -1
    }
}
