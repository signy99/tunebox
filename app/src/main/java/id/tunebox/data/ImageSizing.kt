package id.tunebox.data

/** Logika murni ukuran bitmap (diuji unit test). */
object ImageSizing {
    /** inSampleSize pangkat-2 agar sisi terpanjang <= maxPx. */
    fun sampleSize(width: Int, height: Int, maxPx: Int): Int {
        if (width <= 0 || height <= 0 || maxPx <= 0) return 1
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= maxPx) sample *= 2
        return sample
    }

    /** Perkiraan byte bitmap ARGB_8888 setelah downsample. */
    fun decodedBytes(width: Int, height: Int, maxPx: Int): Long {
        val s = sampleSize(width, height, maxPx)
        return (width / s).toLong() * (height / s) * 4L
    }
}
