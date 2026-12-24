package io.github.batatinha.stremio.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Base64
import android.util.Log
import com.google.android.gms.tasks.Tasks
import org.tensorflow.lite.Interpreter
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * X-Ray by faces: who is actually on screen in the paused frame. ML Kit finds
 * the faces (offline), each is aligned by the eyes the way MobileFaceNet was
 * trained (ArcFace template), and its embedding is compared with the
 * embeddings of the cast photos. Runs only on pause: nothing while playing.
 */
object Faces {
    private const val TAG = "StremioFaces"
    private const val SIZE = 112
    private const val MODEL_THREADS = 4
    private const val EMBEDDING = 128
    private const val MAX_SAVED = 1500 // photos, about 700 bytes each
    // Cosine similarity for "same person": a photo shoot against a film frame
    // (light, angle, years) scores lower than two photos would.
    private const val MATCH = 0.36f
    // And clearly ahead of the next actor, or it is a guess.
    private const val MARGIN = 0.05f
    // Or a clear winner below the bar: the cast photo is often decades newer
    // than the film (Keanu Reeves today against The Matrix scored 0.32, the
    // next actor 0.16). Same rule as the subgen and TV X-Ray.
    private const val CLEAR_MATCH = 0.28f
    private const val CLEAR_MARGIN = 0.12f

    /** Whether the best score names its actor, given the runner-up's. */
    internal fun named(top: Float, second: Float): Boolean =
        (top >= MATCH && top - second >= MARGIN) || (top >= CLEAR_MATCH && top - second >= CLEAR_MARGIN)

    // ArcFace's 112×112 template: where the eyes go.
    private const val EYE_LEFT_X = 38.2946f
    private const val EYE_RIGHT_X = 73.5318f
    private const val EYE_Y = 51.6f

    private var interpreter: Interpreter? = null
    private val photoEmbeddings = HashMap<String, FloatArray?>()
    // A pause while the cast is being learnt waits for it instead of starting over.
    private val learning = Mutex()

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.06f)
                .build(),
        )
    }

    /** Learns the cast's faces ahead of the first pause. */
    suspend fun learn(cast: List<Xray.Member>) {
        withContext(Dispatchers.Default) { castEmbeddings(cast) }
    }

    /** The cast members on screen in the current frame, biggest face first. */
    suspend fun onScreen(frame: Bitmap, cast: List<Xray.Member>): List<Xray.Member> = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        Log.d(TAG, "looking for ${cast.size} cast members")
        val faces = detect(frame).sortedByDescending { it.boundingBox.width() }
        if (faces.isEmpty()) {
            Log.d(TAG, "no face in the frame")
            return@withContext emptyList()
        }
        val known = castEmbeddings(cast)
        val found = LinkedHashMap<String, Xray.Member>()
        for (face in faces) {
            val embedding = embed(align(frame, face) ?: continue) ?: continue
            val scored = known.map { (member, e) -> member to cosine(embedding, e) }.sortedByDescending { it.second }
            val best = scored.firstOrNull() ?: continue
            val second = scored.getOrNull(1)?.second ?: -1f
            Log.d(TAG, "face ${face.boundingBox.width()}px: ${scored.take(3).joinToString { "${it.first.actor} %.2f".format(it.second) }}")
            if (named(best.second, second)) found.putIfAbsent(best.first.actor, best.first)
        }
        Log.d(TAG, "${faces.size} faces, ${found.size} known, ${known.size} photos, in ${System.currentTimeMillis() - started} ms")
        found.values.toList()
    }

    private fun detect(bitmap: Bitmap): List<Face> =
        runCatching { Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0))) }
            .onFailure { Log.w(TAG, "detect: $it") }
            .getOrDefault(emptyList())

    /** Each cast photo's face embedding, worked out once (in parallel) and kept on the phone. */
    private suspend fun castEmbeddings(cast: List<Xray.Member>): List<Pair<Xray.Member, FloatArray>> = learning.withLock { coroutineScope {
        val gate = Semaphore(4)
        cast.filter { it.photo != null }.map { member ->
            async(Dispatchers.IO) {
                val url = member.photo!!
                val (known, cached) = synchronized(photoEmbeddings) { photoEmbeddings.containsKey(url) to photoEmbeddings[url] }
                val embedding = if (known) cached else readSaved(url)?.also {
                    synchronized(photoEmbeddings) { photoEmbeddings[url] = it }
                } ?: gate.withPermit {
                    val photo = download(url)
                    val face = photo?.let { detect(it).maxByOrNull { f -> f.boundingBox.width() } }
                    val e = if (photo != null && face != null) align(photo, face)?.let(::embed) else null
                    // Not fetched: tried again on the next pause.
                    if (photo != null) synchronized(photoEmbeddings) { photoEmbeddings[url] = e }
                    if (e != null) save(url, e)
                    e
                }
                embedding?.let { member to it }
            }
        }.awaitAll().filterNotNull()
    } }

    private fun download(url: String): Bitmap? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", "StremioMobileXray/1.0")
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** The face turned level and scaled so the eyes sit where the model expects them. */
    private fun align(source: Bitmap, face: Face): Bitmap? {
        val left = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val right = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val matrix = Matrix()
        if (left != null && right != null) {
            // ML Kit's "left eye" is the person's left: on the right of the picture.
            val (l, r) = if (left.x < right.x) left to right else right to left
            val angle = Math.toDegrees(atan2((r.y - l.y).toDouble(), (r.x - l.x).toDouble())).toFloat()
            val distance = hypot(r.x - l.x, r.y - l.y)
            if (distance < 4f) return null
            val scale = (EYE_RIGHT_X - EYE_LEFT_X) / distance
            matrix.postTranslate(-(l.x + r.x) / 2, -(l.y + r.y) / 2)
            matrix.postRotate(-angle)
            matrix.postScale(scale, scale)
            matrix.postTranslate((EYE_LEFT_X + EYE_RIGHT_X) / 2, EYE_Y)
        } else {
            val box = face.boundingBox
            if (box.width() < 8) return null
            val scale = SIZE / box.width().toFloat()
            matrix.postTranslate(-box.left.toFloat(), -box.top.toFloat())
            matrix.postScale(scale, scale)
        }
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    @Synchronized
    private fun embed(face: Bitmap): FloatArray? = runCatching {
        val model = interpreter ?: Interpreter(loadModel(), Interpreter.Options().setNumThreads(MODEL_THREADS)).also { interpreter = it }
        val input = planar(face)
        // The model takes two faces (it was built to compare a pair): the same one twice.
        val output = Array(2) { FloatArray(128) }
        model.runForMultipleInputsOutputs(arrayOf(input, input), mapOf(0 to output))
        normalize(output[0])
    }.onFailure { Log.w(TAG, "embed: $it") }.getOrNull()

    /** RGB 0..1, channels first (1×3×112×112). */
    private fun planar(face: Bitmap): ByteBuffer {
        val pixels = IntArray(SIZE * SIZE)
        face.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        val buffer = ByteBuffer.allocateDirect(3 * SIZE * SIZE * 4).order(ByteOrder.nativeOrder())
        for (shift in intArrayOf(16, 8, 0)) for (p in pixels) buffer.putFloat(((p shr shift) and 0xff) / 255f)
        buffer.rewind()
        return buffer
    }

    private var appContext: Context? = null

    // Named after the model: another one gives other numbers.
    private fun saved() = appContext?.getSharedPreferences("xray-faces-v1", Context.MODE_PRIVATE)

    private fun readSaved(url: String): FloatArray? = runCatching {
        val bytes = Base64.decode(saved()?.getString(url, null) ?: return null, Base64.NO_WRAP)
        if (bytes.size != EMBEDDING * 4) return null
        FloatArray(EMBEDDING).also { ByteBuffer.wrap(bytes).asFloatBuffer().get(it) }
    }.getOrNull()

    private fun save(url: String, embedding: FloatArray) {
        val prefs = saved() ?: return
        val bytes = ByteBuffer.allocate(embedding.size * 4)
        bytes.asFloatBuffer().put(embedding)
        val edit = prefs.edit()
        if (prefs.all.size >= MAX_SAVED) edit.clear()
        edit.putString(url, Base64.encodeToString(bytes.array(), Base64.NO_WRAP)).apply()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun loadModel(): ByteBuffer {
        val bytes = appContext!!.assets.open("xray/face_recognizer.tflite").use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
    }

    private fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat().takeIf { it > 0f } ?: return v
        return FloatArray(v.size) { v[it] / n }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}
