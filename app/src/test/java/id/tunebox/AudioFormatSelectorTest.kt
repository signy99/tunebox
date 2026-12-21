package id.tunebox

import id.tunebox.data.StreamFormat
import id.tunebox.player.AudioFormatSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFormatSelectorTest {
    private fun f(itag: Int, mime: String, kbps: Int) =
        StreamFormat(itag, mime, kbps * 1000, "https://example.invalid/$itag")

    @Test fun opus160BeatsAac128() {
        val picked = AudioFormatSelector.select(listOf(
            f(140, "audio/mp4; codecs=\"mp4a.40.2\"", 128),
            f(251, "audio/webm; codecs=\"opus\"", 160),
            f(250, "audio/webm; codecs=\"opus\"", 64),
        ))
        assertEquals(251, picked?.itag)
        assertEquals("OPUS 160 kbps", picked?.badge)
    }

    @Test fun aac128BeatsLowOpus() {
        val picked = AudioFormatSelector.select(listOf(
            f(249, "audio/webm; codecs=\"opus\"", 50),
            f(140, "audio/mp4; codecs=\"mp4a.40.2\"", 128),
        ))
        assertEquals(140, picked?.itag)
    }

    @Test fun highestAacWinsWithoutOpus() {
        val picked = AudioFormatSelector.select(listOf(
            f(139, "audio/mp4; codecs=\"mp4a.40.5\"", 48),
            f(140, "audio/mp4; codecs=\"mp4a.40.2\"", 128),
            f(141, "audio/mp4; codecs=\"mp4a.40.2\"", 256),
        ))
        assertEquals(141, picked?.itag)
    }

    @Test fun emptyIsNull() {
        assertNull(AudioFormatSelector.select(emptyList()))
    }

    private fun fc(itag: Int, mime: String, kbps: Int, client: String) =
        StreamFormat(itag, mime, kbps * 1000, "https://example.invalid/$client/$itag",
            clientName = client)

    @Test fun rankedStrictQualityOrderAcrossClients() {
        // Reproduksi kasus boss 15 Des: IOS 251 OPUS 163 harus nomor satu,
        // AAC 50 tidak boleh muncul sebelum Opus/AAC yang lebih tinggi.
        val opus = "audio/webm; codecs=\"opus\""
        val aac = "audio/mp4; codecs=\"mp4a.40.2\""
        val ranked = AudioFormatSelector.ranked(listOf(
            fc(139, aac, 50, "IOS"),
            fc(140, aac, 129, "ANDROID"),
            fc(251, opus, 152, "ANDROID"),
            fc(249, opus, 50, "IOS"),
            fc(251, opus, 163, "IOS"),
            fc(250, opus, 70, "IOS"),
            fc(140, aac, 131, "IOS"),
            fc(251, opus, 148, "ANDROID_VR"),
        ))
        assertEquals(
            listOf(163, 152, 148, 131, 129, 70, 50, 50),
            ranked.map { it.bitrateBps / 1000 },
        )
        assertEquals("IOS", ranked.first().clientName)
        assertEquals("OPUS 163 kbps", ranked.first().badge)
        // AAC 50 di bawah Opus 70 (tier), hanya di atas Opus 50.
        val aac50 = ranked.indexOfFirst { it.itag == 139 }
        val opus70 = ranked.indexOfFirst { it.itag == 250 }
        assertEquals(true, opus70 < aac50)
    }

    @Test fun fallbackDescendsOneStepAtATime() {
        // Simulasi urutan fallback: mulai dari kandidat 0, tiap kegagalan
        // nyata hanya turun satu indeks, tidak pernah melompat ke AAC 50.
        val opus = "audio/webm; codecs=\"opus\""
        val aac = "audio/mp4; codecs=\"mp4a.40.2\""
        val ranked = AudioFormatSelector.ranked(listOf(
            fc(139, aac, 50, "IOS"), fc(251, opus, 163, "IOS"),
            fc(140, aac, 129, "IOS"), fc(251, opus, 152, "ANDROID"),
        ))
        var idx = 0
        val visited = mutableListOf(ranked[idx].badge)
        repeat(2) { idx++; visited.add(ranked[idx].badge) }
        assertEquals(listOf("OPUS 163 kbps", "OPUS 152 kbps", "AAC 129 kbps"), visited)
    }
}
