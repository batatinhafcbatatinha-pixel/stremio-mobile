package io.github.batatinha.stremio.player

import android.media.MediaDataSource
import java.io.IOException

/**
 * A video over HTTP for MediaExtractor, read in small blocks kept in memory.
 * Android's own HTTP source opens a new connection for every seek and reads
 * megabytes ahead; preview frames jump around, so here a jump costs one short
 * range request on a kept-alive connection, and the video's index, read once,
 * stays cached. Shared by the decoders of one video.
 */
class HttpSource(private val url: String, private val lean: Boolean = false) : MediaDataSource() {
    private val cache = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > MAX_BLOCKS
    }
    @Volatile private var length = -1L
    // Blocks read while a MediaExtractor opens the file (header, index): every
    // reader needs them again, so they never leave memory.
    private val pinned = java.util.concurrent.ConcurrentHashMap<Long, ByteArray>()
    private val opening = ThreadLocal<Boolean>()

    /** Runs [block] (an extractor opening the file) with every block it reads kept. */
    fun <T> pinning(block: () -> T): T {
        opening.set(true)
        try { return block() } finally { opening.set(false) }
    }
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
    @Volatile private var run = 0

    /** Cached, being fetched ahead, or fetched now; a sequential read fetches the next blocks in parallel. */
    private fun block(index: Long): ByteArray {
        pinned[index]?.let { return it }
        // Also the file's ends, where containers keep their index (MKV cues, MP4 moov),
        // read again by every seek of a fresh extractor.
        val edge = index < EDGE_BLOCKS || (length > 0 && index >= (length - 1) / BLOCK - EDGE_BLOCKS)
        if (opening.get() == true || edge) return load(index).also { pinned[index] = it }
        return load(index)
    }

    private fun load(index: Long): ByteArray {
        run = if (index == lastIndex + 1) run + 1 else 0
        val sequential = run >= 2
        lastIndex = index
        // A jump (a key frame somewhere): its sample usually runs into the next
        // block, so that one is asked for now, alongside, instead of after.
        // Reading forward (an exact frame): a few blocks ahead.
        // Lean (a torrent): only the blocks asked for, every extra one is a
        // piece the swarm fetches instead of the film's.
        val ahead = if (lean) 0L else if (sequential) READ_AHEAD else if (run == 0) 1L else 0L
        if (ahead > 0) {
            for (next in index + 1..index + ahead) {
                if (length >= 0 && next * BLOCK >= length) break
                if (synchronized(cache) { cache.containsKey(next) }) continue
                pending.computeIfAbsent(next) { n -> pool.submit<ByteArray> { try { fetch(n) } finally { pending.remove(n) } } }
            }
        }
        synchronized(cache) { cache[index] }?.let { return it }
        pending[index]?.let { future ->
            try { return future.get() } catch (_: Throwable) {}
        }
        // Readers wanting the same block (the index at the end of a file) share one request.
        val mine = java.util.concurrent.CompletableFuture<ByteArray>()
        val other = pending.putIfAbsent(index, mine)
        if (other != null) {
            try { return other.get() } catch (_: Throwable) {}
            return fetch(index)
        }
        try {
            return fetch(index).also { mine.complete(it) }
        } catch (error: Throwable) {
            mine.completeExceptionally(error)
            throw error
        } finally {
            pending.remove(index, mine)
        }
    }

    /**
     * A block, again on a new connection when one drops midway (debrid servers
     * close them). Lean: one try, a torrent's piece is not worth waiting for twice.
     */
    private fun fetch(index: Long): ByteArray {
        val attempts = if (lean) 1 else ATTEMPTS
        var last: Throwable? = null
        repeat(attempts) { attempt ->
            try {
                return fetchOnce(index)
            } catch (error: IOException) {
                last = error
                // The redirect target may have expired: start from the addon's URL again.
                if (attempt > 0) resolved = null
                // Debrid servers reset bursts of connections: give them a moment.
                if (attempt < attempts - 1) Thread.sleep(BACKOFF_MS[attempt])
            }
        }
        throw last!!
    }

    // Requests in flight, so they can be dropped at once.
    private val calls: MutableSet<okhttp3.Call> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Drops every request in flight: their readers get an error instead of waiting on the server. */
    fun cancel() {
        calls.forEach { it.cancel() }
    }

    private fun fetchOnce(index: Long): ByteArray {
        synchronized(cache) { cache[index] }?.let { return it }
        val start = index * BLOCK
        // Never past the end: some debrid servers promise the whole range and then cut it short.
        val last = if (length > 0) minOf(start + BLOCK, length) - 1 else start + BLOCK - 1
        val request = okhttp3.Request.Builder().url(resolved ?: url).header("Range", "bytes=$start-$last").build()
        // One shared client: connections stay open (HTTP/2 when the server has it),
        // so a block costs a request, not a new TLS handshake.
        val call = client.newCall(request)
        calls.add(call)
        try { call.execute().use { response ->
            val code = response.code
            if (resolved == null) resolved = response.request.url.toString()
            if (code != 206 && !(code == 200 && start == 0L)) throw IOException("HTTP $code")
            response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { length = it }
            if (length < 0) length = response.body?.contentLength() ?: -1
            val input = response.body?.byteStream() ?: throw IOException("no body")
            val out = java.io.ByteArrayOutputStream(BLOCK.toInt())
            val chunk = ByteArray(32 * 1024)
            while (out.size() < BLOCK) {
                val read = try {
                    input.read(chunk, 0, minOf(chunk.size, (BLOCK - out.size()).toInt()))
                } catch (error: IOException) {
                    // Cut short at the file's end: what came is the whole block.
                    if (length > 0 && start + out.size() >= length) -1 else throw error
                }
                if (read < 0) break
                out.write(chunk, 0, read)
            }
            val data = out.toByteArray()
            synchronized(cache) { cache[index] = data }
            return data
        } } finally {
            calls.remove(call)
        }
    }

    override fun close() {
        synchronized(cache) { cache.clear() }
    }

    private companion object {
        const val BLOCK = 256L * 1024
        const val MAX_BLOCKS = 96 // 24 MB at most per video
        const val READ_AHEAD = 3L
        const val EDGE_BLOCKS = 6L
        val client: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(12, 2, java.util.concurrent.TimeUnit.MINUTES))
            .build()
        const val ATTEMPTS = 5
        val BACKOFF_MS = longArrayOf(500, 1500, 3000, 5000)
        val pool: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(8) { task ->
            Thread(task, "thumb-read").apply { isDaemon = true }
        }
    }
}
