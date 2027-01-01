package com.inferno.gallery.data.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.ai.edge.litert.Interpreter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.max

/**
 * Optional offline CLIP ViT-B/32 + LAION Aesthetics v1 model.
 *
 * The published LiteRT artifact combines the image encoder and linear aesthetic head.
 * Input is RGB float32 [1,224,224,3] in [0,1]; output is a roughly 1-10 score.
 */
object ClipAestheticModelManager {
    const val MODEL_SIZE_BYTES = 176L * 1024L * 1024L
    const val MODEL_SHA256 = "4832beee5a952acc433de18443db675fe6eb196dfe84efdef86f8bea9a88d664"
    const val MODEL_URL = "https://huggingface.co/Binjia/clip-aesthetic-litert/resolve/115146b/clip_aesthetic.tflite"
    const val MODEL_LICENSE = "MIT"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), "clip_aesthetic.tflite")

    fun isDownloaded(context: Context): Boolean {
        val file = modelFile(context)
        return file.isFile && file.length() > 0L
    }

    suspend fun download(
        context: Context,
        onProgress: (Int) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val destination = modelFile(context)
            destination.parentFile?.mkdirs()
            val temporary = File(destination.parentFile, destination.name + ".part")
            if (temporary.exists() && !temporary.delete()) {
                throw IllegalStateException("Could not clear an incomplete previous model download")
            }
            val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 90_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "PhotonGallery/1.0")
            }
            try {
                connection.connect()
                if (connection.responseCode !in 200..299) {
                    throw IllegalStateException("Model download failed: HTTP ${connection.responseCode}")
                }
                val expectedLength = connection.contentLengthLong
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            received += count
                            val denominator = expectedLength.takeIf { it > 0L } ?: MODEL_SIZE_BYTES
                            onProgress(((received * 100L) / denominator).toInt().coerceIn(0, 99))
                        }
                        output.fd.sync()
                    }
                }
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(MODEL_SHA256, ignoreCase = true)) {
                    temporary.delete()
                    throw SecurityException("Downloaded aesthetic model failed SHA-256 verification")
                }
                if (destination.exists() && !destination.delete()) {
                    throw IllegalStateException("Could not replace the existing model file")
                }
                if (!temporary.renameTo(destination)) {
                    throw IllegalStateException("Could not finalize the downloaded model")
                }
                onProgress(100)
                destination
            } finally {
                connection.disconnect()
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    fun openScorer(context: Context): ClipAestheticScorer {
        val file = modelFile(context)
        check(file.isFile) { "Download the CLIP aesthetic model first" }
        val options = Interpreter.Options().apply { setNumThreads(3) }
        return ClipAestheticScorer(context.applicationContext, Interpreter(file, options))
    }
}

class ClipAestheticScorer internal constructor(
    private val context: Context,
    private val interpreter: Interpreter
) : AutoCloseable {

    suspend fun score(uri: Uri): Float = withContext(Dispatchers.IO) {
        val bitmap = decodeCenterCrop(uri)
        try {
            score(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    fun score(bitmap: Bitmap): Float {
        require(!bitmap.isRecycled) { "Cannot score a recycled bitmap" }
        require(bitmap.width > 0 && bitmap.height > 0) { "Cannot score an empty bitmap" }
        val resized = if (bitmap.width == 224 && bitmap.height == 224) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, 224, 224, true)
        }
        try {
            val input = ByteBuffer.allocateDirect(224 * 224 * 3 * 4).order(ByteOrder.nativeOrder())
            for (y in 0 until 224) {
                for (x in 0 until 224) {
                    val pixel = resized.getPixel(x, y)
                    input.putFloat(((pixel shr 16) and 0xFF) / 255f)
                    input.putFloat(((pixel shr 8) and 0xFF) / 255f)
                    input.putFloat((pixel and 0xFF) / 255f)
                }
            }
            input.rewind()
            val output = Array(1) { FloatArray(1) }
            interpreter.run(input, output)
            return output[0][0].takeIf { it.isFinite() }?.coerceIn(1f, 10f)
                ?: throw IllegalStateException("Aesthetic model returned a non-finite score")
        } finally {
            if (resized !== bitmap && !resized.isRecycled) resized.recycle()
        }
    }

    private fun decodeCenterCrop(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val scale = max(224f / info.size.width, 224f / info.size.height)
            decoder.setTargetSize(
                ceil(info.size.width * scale).toInt().coerceAtLeast(224),
                ceil(info.size.height * scale).toInt().coerceAtLeast(224)
            )
        }
        val left = ((decoded.width - 224) / 2).coerceAtLeast(0)
        val top = ((decoded.height - 224) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(decoded, left, top, 224, 224)
        if (cropped !== decoded) decoded.recycle()
        return cropped
    }

    override fun close() {
        interpreter.close()
    }
}
