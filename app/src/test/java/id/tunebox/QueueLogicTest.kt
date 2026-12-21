package id.tunebox

import id.tunebox.data.Track
import id.tunebox.player.QueueLogic
import id.tunebox.player.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlin.random.Random
import org.junit.Test

/** Jalur lagu selesai (ENDED) -> auto-next. */
class QueueLogicTest {
    @Test fun endedLanjutKeBerikutnya() {
        assertEquals(1, QueueLogic.nextIndex(5, 0, auto = true,
            RepeatMode.OFF, shuffle = false, shuffleTarget = null))
        assertEquals(4, QueueLogic.nextIndex(5, 3, auto = true,
            RepeatMode.OFF, shuffle = false, shuffleTarget = null))
    }
    @Test fun akhirAntreanRepeatMatiBerhentiSah() {
        assertNull(QueueLogic.nextIndex(5, 4, auto = true,
            RepeatMode.OFF, shuffle = false, shuffleTarget = null))
    }
    @Test fun repeatAllMemutarBalik() {
        assertEquals(0, QueueLogic.nextIndex(5, 4, auto = true,
            RepeatMode.ALL, shuffle = false, shuffleTarget = null))
    }
    @Test fun repeatOneMengulangLaguSama() {
        assertEquals(2, QueueLogic.nextIndex(5, 2, auto = true,
            RepeatMode.ONE, shuffle = false, shuffleTarget = null))
    }
    @Test fun shufflePakaiTargetPreResolve() {
        assertEquals(3, QueueLogic.nextIndex(5, 0, auto = true,
            RepeatMode.OFF, shuffle = true, shuffleTarget = 3))
    }
    @Test fun radioTidakMengulangYangSudahDiputar() {
        fun tr(id: String) = Track(id, "Lagu $id", "Artis", null, 0L)
        val fetched = listOf(tr("a"), tr("b"), tr("b"), tr("c"), tr("d"))
        val fresh = QueueLogic.filterRadio(fetched, setOf("a", "c"))
        assertEquals(listOf("b", "d"), fresh.map { it.id })
    }
    @Test fun nextManualDiAkhirMemutarBalik() {
        assertEquals(0, QueueLogic.nextIndex(5, 4, auto = false,
            RepeatMode.OFF, shuffle = false, shuffleTarget = null))
    }

    @Test fun shuffleKantongTiapLaguTepatSekali() {
        val order = QueueLogic.shuffledOrder(10, currentIndex = 3,
            random = Random(42))
        assertEquals(3, order.first())
        assertEquals((0 until 10).toList(), order.sorted())
        assertEquals(10, order.distinct().size)
    }
    @Test fun shuffleTanpaLaguAktifPermutasiPenuh() {
        val order = QueueLogic.shuffledOrder(8, currentIndex = -1,
            random = Random(7))
        assertEquals((0 until 8).toList(), order.sorted())
    }
    @Test fun siklusBaruTidakMulaiDenganLaguTerakhir() {
        for (seed in 0 until 50) {
            val order = QueueLogic.reshuffledOrder(6, avoidFirst = 2,
                random = Random(seed))
            assertTrue(order.first() != 2)
            assertEquals((0 until 6).toList(), order.sorted())
        }
        assertEquals(listOf(0),
            QueueLogic.reshuffledOrder(1, avoidFirst = 0, random = Random(1)))
        assertTrue(QueueLogic.shuffledOrder(0, -1).isEmpty())
    }
    @Test fun radioBuangLaguDanArtisTerblokir() {
        fun tr(id: String, artist: String) = Track(id, "Lagu $id", artist, null, 0L)
        val fetched = listOf(tr("a", "Satu"), tr("b", "Dua"),
            tr("c", "tiga"), tr("d", "Empat"))
        val fresh = QueueLogic.filterRadio(fetched, emptySet(),
            blockedIds = setOf("b"), blockedArtists = setOf("Tiga"))
        assertEquals(listOf("a", "d"), fresh.map { it.id })
    }
}
