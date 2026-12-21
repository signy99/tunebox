package id.tunebox

import id.tunebox.data.LibraryMixLogic
import id.tunebox.data.PlayEvent
import id.tunebox.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Logika murni LibraryStore: Daily Mix, kemarin, gabung backup, blokir. */
class LibraryStoreLogicTest {

    private fun track(id: String, artist: String = "Artis $id") =
        Track(id = id, title = "Lagu $id", artist = artist)

    @Test fun dailyMixDeterministikPerHariDanBergantiBesok() {
        val pool = (1..40).map { track("id$it") }
        val hariIni = LibraryMixLogic.daySeed(2026, 355)
        val besok = LibraryMixLogic.daySeed(2026, 356)
        val a = LibraryMixLogic.dailyMix(pool, hariIni)
        // Urutan masukan tidak berpengaruh, hasil sama sepanjang hari.
        assertEquals(a, LibraryMixLogic.dailyMix(pool.reversed(), hariIni))
        assertEquals(25, a.size)
        assertEquals(a.size, a.distinctBy { it.id }.size)
        assertTrue(a != LibraryMixLogic.dailyMix(pool, besok))
    }

    @Test fun dailyMixDedupeDanBuangIdKosong() {
        val pool = listOf(track("a"), track("a"), track(""), track("b"))
        val hasil = LibraryMixLogic.dailyMix(pool, seed = 1L)
        assertEquals(setOf("a", "b"), hasil.map { it.id }.toSet())
    }

    @Test fun kemarinHanyaRentangKemarinUrutanTerakhirDiputar() {
        val start = 1_000_000L
        val end = start + 86_400_000L
        val events = listOf(
            PlayEvent("a", "A", "X", start + 10),
            PlayEvent("b", "B", "X", start + 20),
            PlayEvent("a", "A", "X", start + 30), // a terakhir diputar
            PlayEvent("c", "C", "X", end),        // hari ini, bukan kemarin
            PlayEvent("d", "D", "X", start - 1),  // dua hari lalu
        )
        val hasil = LibraryMixLogic.yesterdayEvents(events, start, end)
        assertEquals(listOf("a", "b"), hasil.map { it.trackId })
        assertTrue(LibraryMixLogic.yesterdayEvents(emptyList(), start, end).isEmpty())
    }

    @Test fun gabungBackupTidakMenghapusDanDedupe() {
        val lama = listOf(track("a"), track("b"))
        val impor = listOf(track("b"), track("c"), track("c"))
        assertEquals(listOf("a", "b", "c"),
            LibraryMixLogic.mergeTracks(lama, impor).map { it.id })

        val events = LibraryMixLogic.mergePlayEvents(
            listOf(PlayEvent("a", "A", "X", 100)),
            listOf(PlayEvent("a", "A", "X", 100), PlayEvent("b", "B", "X", 50)),
        )
        assertEquals(listOf("b" to 50L, "a" to 100L),
            events.map { it.trackId to it.atMs })
    }

    @Test fun blokirPerLaguDanArtisTanpaPekaHuruf() {
        val lagu = track("AbC123", artist = "Dewa 19")
        assertTrue(LibraryMixLogic.isBlocked(lagu, setOf("AbC123"), emptySet()))
        assertTrue(LibraryMixLogic.isBlocked(lagu, emptySet(), setOf("dewa 19")))
        // Id lagu peka huruf: beda kapital bukan lagu yang sama.
        assertFalse(LibraryMixLogic.isBlocked(lagu, setOf("abc123"), emptySet()))
        assertFalse(LibraryMixLogic.isBlocked(lagu, emptySet(), setOf("noah")))
    }
}
