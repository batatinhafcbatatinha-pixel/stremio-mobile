package io.github.batatinha.stremio.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Seek bar thumbnails kept on disk, as the web player's thumbnailStore: the
 * second time a video opens, the bar has its frames at once instead of
 * reading them again over the network. Small JPEGs, one folder per video,
 * only the most recent videos kept.
 */
class ThumbStore private constructor(private val dir: File) {
    fun save(frame: FramePreview.Frame) {
        val file = File(dir, "${(frame.atSeconds * 1000).toLong()}.jpg")
        if (file.exists()) return
        writer.execute {
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                tmp.outputStream().use { frame.bitmap.compress(Bitmap.CompressFormat.JPEG, 72, it) }
                tmp.renameTo(file)
            }
        }
    }

    suspend fun load(): List<FramePreview.Frame> = withContext(Dispatchers.IO) {
        dir.setLastModified(System.currentTimeMillis())
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        dir.listFiles { f -> f.name.endsWith(".jpg") }.orEmpty().sortedByDescending { it.lastModified() }.take(80).mapNotNull { file ->
            val ms = file.name.removeSuffix(".jpg").toLongOrNull() ?: return@mapNotNull null
            BitmapFactory.decodeFile(file.path, options)?.let { FramePreview.Frame(it, ms / 1000.0) }
        }
    }

    companion object {
        private const val KEEP_VIDEOS = 40
        private val writer = Executors.newSingleThreadExecutor { Thread(it, "thumb-store").apply { isDaemon = true } }

        /** The store of one video file; [key] stays the same across sessions (title + file name), unlike debrid URLs. */
        fun open(context: Context, key: String): ThumbStore {
            val root = File(context.cacheDir, "thumbs")
            val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            writer.execute {
                val entries = root.listFiles() ?: return@execute
                if (entries.size > KEEP_VIDEOS) {
                    entries.map { it to it.lastModified() }
                        .sortedByDescending { it.second }
                        .drop(KEEP_VIDEOS)
                        .forEach { (file, _) -> file.deleteRecursively() }
                }
            }
            return ThumbStore(File(root, digest))
        }
    }
}
