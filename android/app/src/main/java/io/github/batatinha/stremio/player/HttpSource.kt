package io.github.batatinha.stremio.player

import android.media.MediaDataSource
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A video over HTTP for MediaExtractor, read in small blocks kept in memory.
 * Android's own HTTP source opens a new connection for every seek and reads
 * megabytes ahead; preview frames jump around, so here a jump costs one short
 * range request on a kept-alive connection, and the video's index, read once,
 * stays cached. Shared by the decoders of one video.
 */
class HttpSource(private val url: String) : MediaDataSource() {
    private val cache = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > MAX_BLOCKS
    }
    @Volatile private var length = -1L
    // Where the URL redirects to, found on the first read: every block after it
    // goes straight there instead of paying for the redirect again.
    @Volatile private var resolved: String? = null

    override fun getSize(): Long {
        if (length < 0) block(0)
        return length
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = try {
        read(position, buffer, offset, size)
    } catch (error: Throwable) {
        android.util.Log.w("StremioThumbs", "read $position+$size from $url failed: $error")
        throw error
    }

    private fun read(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        val total = getSize()
        if (position >= total) return -1
        var done = 0
        var at = position
        while (done < size && at < total) {
            val index = at / BLOCK
            val data = block(index)
            val inside = (at - index * BLOCK).toInt()
            if (inside >= data.size) break
            val count = minOf(size - done, data.size - inside)
            System.arraycopy(data, inside, buffer, offset + done, count)
            done += count
            at += count
        }
        return if (done == 0) -1 else done
    }

    private val pending = java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.Future<ByteArray>>()
    @Volatile private var lastIndex = -2L

    /** Cached, being fetched ahead, or fetched now; a sequential read fetches the next blocks in parallel. */
    private fun block(index: Long): ByteArray {
        val sequential = index == lastIndex + 1
        lastIndex = index
        if (sequential) {
            for (next in index + 1..index + READ_AHEAD) {
                if (length >= 0 && next * BLOCK >= length) break
                if (synchronized(cache) { cache.containsKey(next) }) continue
                pending.computeIfAbsent(next) { n -> pool.submit<ByteArray> { try { fetch(n) } finally { pending.remove(n) } } }
            }
        }
        synchronized(cache) { cache[index] }?.let { return it }
        pending[index]?.let { future ->
            try { return future.get() } catch (_: Throwable) {}
        }
        return fetch(index)
    }

    private fun fetch(index: Long): ByteArray {
        synchronized(cache) { cache[index] }?.let { return it }
        val start = index * BLOCK
        // Not disconnected: reading the range to its end returns the
        // connection to the keep-alive pool for the next block.
        val connection = URL(resolved ?: url).openConnection() as HttpURLConnection
        run {
            connection.connectTimeout = 5_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Range", "bytes=$start-${start + BLOCK - 1}")
            val code = connection.responseCode
            if (resolved == null) resolved = connection.url.toString()
            if (code != 206 && !(code == 200 && start == 0L)) throw IOException("HTTP $code")
            connection.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { length = it }
            if (length < 0) length = connection.getHeaderFieldLong("Content-Length", -1)
            val data = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(BLOCK.toInt())
                val chunk = ByteArray(32 * 1024)
                while (out.size() < BLOCK) {
                    val read = input.read(chunk, 0, minOf(chunk.size, (BLOCK - out.size()).toInt()))
                    if (read < 0) break
                    out.write(chunk, 0, read)
                }
                out.toByteArray()
            }
            synchronized(cache) { cache[index] = data }
            return data
        }
    }

    override fun close() {
        synchronized(cache) { cache.clear() }
    }

    private companion object {
        const val BLOCK = 256L * 1024
        const val MAX_BLOCKS = 96 // 24 MB at most per video
        const val READ_AHEAD = 4L
        val pool: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(4) { task ->
            Thread(task, "thumb-read").apply { isDaemon = true }
        }
    }
}
