package io.github.batatinha.stremio.streams

import io.github.batatinha.stremio.core.StreamGroup
import io.github.batatinha.stremio.core.StreamItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** The streams that would only fail are not listed: the cases of the TV and Web tests. */
class PlayableTest {
    private val runtime = 92 * 60_000L
    private fun torrent(hash: String, text: String, name: String = "Torrentio\n1080p") = StreamItem(name, text, "torrent", null, null, hash)
    private val remux = torrent("a", "Film.1080p.BDRemux.x264\n👤 5 💾 25 GB")
    private val small = torrent("b", "Film.1080p.x264.AAC\n👤 1 💾 700 MB")

    private fun list(counted: Map<String, Int>, vararg streams: StreamItem) =
        rank(listOf(StreamGroup("Addon", "ready", streams.toList())), StreamSort.Addon, runtime, 60.0, counted)
            .joinToString("") { it.stream.infoHash.orEmpty() }

    @Test fun goesWhenTheSeedersNowCannotKeepUp() {
        assertEquals("b", list(mapOf("a" to 1, "b" to 1), remux, small))
        assertEquals("a", list(mapOf("a" to 20, "b" to 0), remux, small))
    }

    @Test fun staysWhenNotCountedOrAllAreWeak() {
        assertEquals("ab", list(emptyMap(), remux, small))
        assertEquals("a", list(mapOf("a" to 0), remux))
    }

    @Test fun staysWhenTheAddonListsManyOrItIsInTheDebridCache() {
        assertEquals("cb", list(mapOf("c" to 1, "b" to 3), torrent("c", "Film.1080p.BDRemux.x264\n👤 80 💾 25 GB"), small))
        assertEquals("db", list(mapOf("d" to 0, "b" to 3), torrent("d", "Film.1080p.x264\n👤 2 💾 25 GB", "[RD+] Torrentio\n1080p"), small))
    }
}
