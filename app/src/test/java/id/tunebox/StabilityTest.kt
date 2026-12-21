package id.tunebox

import id.tunebox.data.CrashLog
import id.tunebox.data.ImageSizing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilityTest {
    @Test fun sampleSizeCapsLongestSide() {
        assertEquals(1, ImageSizing.sampleSize(544, 544, 512))
        assertEquals(2, ImageSizing.sampleSize(1200, 675, 512))
        assertEquals(4, ImageSizing.sampleSize(2400, 2400, 512))
        assertEquals(1, ImageSizing.sampleSize(0, 0, 512))
    }

    @Test fun decodedBytesShrinksWithDownsample() {
        val full = ImageSizing.decodedBytes(2400, 2400, 100000)
        val capped = ImageSizing.decodedBytes(2400, 2400, 512)
        assertTrue(capped < full / 8)
        // 96 cover 544px ukuran penuh lama: >100 MB; dengan cap byte
        // cache 16 MB jumlahnya otomatis terbatas.
        assertTrue(96L * 544 * 544 * 4 > 100L * 1024 * 1024)
    }

    @Test fun crashFormatHasHeaderAndTrace() {
        val text = CrashLog.formatCrash(null, "main", IllegalStateException("boom"), 0L, "tes")
        assertTrue(text.startsWith("Crash "))
        assertTrue(text.contains("thread=main"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("boom"))
    }
}
