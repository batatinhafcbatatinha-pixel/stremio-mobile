package io.github.batatinha.stremio.streams

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as the TV and Web sourceIntelligence tests. */
class BestSortTest {
    private val gb = 1024L * 1024 * 1024
    private fun info(resolution: Int, source: String, seeders: Int, size: Long, codec: String = "H.264") =
        StreamInfo(resolution, null, false, codec, source, null, size, seeders, false, null, null)

    private val all = listOf(
        info(2160, "REMUX", 4, 58 * gb, "H.264"), // starved: 4 seeders cannot feed ~80 Mbps
        info(1080, "BluRay", 300, 14 * gb),
        info(1080, "BluRay", 80, (1.8 * gb).toLong()),
        info(720, "BluRay", 900, 900L * 1024 * 1024),
        info(1080, "WEB-DL", 0, 2 * gb), // nobody seeding
    )
    private val runtime = 92 * 60_000L
    private fun order(mbps: Double) = all.indices.sortedByDescending { all[it].bestScore(runtime, mbps) }

    @Test fun fastLinePicksTheHighestBitrateTheSwarmCanFeed() = assertEquals(1, order(300.0).first())

    @Test fun slowLinePicksTheSmallEncode() {
        assertEquals(2, order(10.0).first())
        assertTrue(order(10.0).indexOf(0) > 1)
    }

    @Test fun aDeadTorrentIsLast() = assertEquals(4, order(300.0).last())

    // Sorting by Quality or Size closed the app when one stream had a size and
    // another did not: `sizeBytes ?: 0` compared a Long with an Int.
    @Test fun qualityAndSizeSortsAcceptStreamsWithoutSize() {
        val group = io.github.batatinha.stremio.core.StreamGroup("Addon", "Ready", listOf(
            io.github.batatinha.stremio.core.StreamItem("Addon 1080p", "BluRay 💾 14 GB", "torrent", null, null),
            io.github.batatinha.stremio.core.StreamItem("Addon 1080p", "BluRay", "torrent", null, null),
            io.github.batatinha.stremio.core.StreamItem("Addon 1080p", "BluRay 💾 2 GB", "torrent", null, null),
        ))
        assertEquals(3, rank(listOf(group), StreamSort.Quality).size)
        assertEquals(3, rank(listOf(group), StreamSort.Size).size)
    }

    // Bad Santa on the phone: the 9.3 GB 4K torrent with 19 seeders stopped to
    // load every few seconds; the same file through Real-Debrid played fine.
    @Test fun aStarvedTorrentLosesToDebridEvenAtTheDefaultSpeed() {
        val torrent4k = StreamInfo(2160, "HDR10", false, "HEVC", "BluRay", null, (9.3 * gb).toLong(), 19, false, null, null)
        val debrid4k = StreamInfo(2160, "HDR10", false, "HEVC", "BluRay", null, (9.3 * gb).toLong(), null, false, null, StreamInfo.Debrid.Cached)
        val debrid1080 = StreamInfo(1080, null, false, "HEVC", "BluRay", null, (2.1 * gb).toLong(), null, false, null, StreamInfo.Debrid.Cached)
        val ranked = listOf(torrent4k, debrid4k, debrid1080).sortedByDescending { it.bestScore(runtime, NetworkSpeed.DEFAULT_MBPS) }
        assertEquals(debrid4k, ranked[0])
        assertEquals(torrent4k, ranked[2])
    }
}
