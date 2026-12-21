package id.tunebox

import id.tunebox.data.PlayEvent
import id.tunebox.data.PlayStatsLogic
import id.tunebox.data.StreamFormat
import id.tunebox.data.Updater
import id.tunebox.player.AudioFormatSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paket update 1.1.0: logika update wajib, statistik lokal,
 *  dan tier format (kasus AAC 131 boss). */
class UpdatePackageTest {

    @Test fun mandatoryOnlyBelowMinimum() {
        assertTrue(Updater.isMandatoryFor(installedCode = 19, minVersionCode = 20))
        assertFalse(Updater.isMandatoryFor(installedCode = 20, minVersionCode = 20))
        assertFalse(Updater.isMandatoryFor(installedCode = 21, minVersionCode = 20))
        assertFalse(Updater.isMandatoryFor(installedCode = 19, minVersionCode = 0))
    }

    @Test fun weeklyStatsCountsLastSevenDays() {
        val now = 1_000_000_000_000L
        val day = 24L * 60 * 60 * 1000
        val events = listOf(
            PlayEvent("a", "Lagu A", "Artis X", now - day),
            PlayEvent("a", "Lagu A", "Artis X", now - 2 * day),
            PlayEvent("b", "Lagu B", "Artis Y", now - 3 * day),
            PlayEvent("c", "Lagu C", "Artis X", now - 30 * day),
        )
        val stats = PlayStatsLogic.weekly(events, now)
        assertEquals(3, stats.totalPlays)
        assertEquals("a", stats.topTracks.first().first.trackId)
        assertEquals(2, stats.topTracks.first().second)
        assertEquals("Artis X", stats.topArtists.first().first)
        assertEquals(listOf("a", "b", "c"),
            PlayStatsLogic.mostPlayedIds(events))
    }

    private fun fmt(mime: String, kbps: Int) = StreamFormat(
        itag = 0, mimeType = mime, bitrateBps = kbps * 1000, url = "x")

    @Test fun aac131IsFallbackNotTopTier() {
        val aac131 = fmt("audio/mp4; codecs=\"mp4a.40.2\"", 131)
        val opus160 = fmt("audio/webm; codecs=\"opus\"", 160)
        assertFalse(AudioFormatSelector.isTopTier(aac131, preferAac = false))
        assertTrue(AudioFormatSelector.isTopTier(opus160, preferAac = false))
        assertTrue(AudioFormatSelector.isTopTier(aac131, preferAac = true))
        // Ranking default tetap Opus di atas AAC 131.
        val ranked = AudioFormatSelector.ranked(listOf(aac131, opus160))
        assertEquals(opus160, ranked.first())
    }
}
