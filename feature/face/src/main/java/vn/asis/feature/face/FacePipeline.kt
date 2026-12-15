package vn.asis.feature.face

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class FacePipeline(
    val embedder: FaceEmbedder,
    private val detector: FaceDetectorWrapper
) {

    suspend fun process(bitmap: Bitmap): FaceSample? {
        val targetSize = embedder.inputSize()
        val face = detector.detectLargest(bitmap) ?: return null
        return withContext(Dispatchers.Default) {
            val aligned = FaceAligner.align(bitmap, face, targetSize)
            try {
                val meanLuma = computeMeanLuma(aligned)
                val embedding = embedder.embed(aligned)
                val thumbBytes = ByteArrayOutputStream().use { out ->
                    aligned.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    out.toByteArray()
                }
                val quality = face.boundingBox.width().toFloat() / bitmap.width.coerceAtLeast(1).toFloat()
                FaceSample(
                    embedding = embedding,
                    meanLuma = meanLuma,
                    quality = quality,
                    eulerY = face.headEulerAngleY,
                    eulerZ = face.headEulerAngleZ,
                    faceFound = true,
                    thumbnailJpeg = thumbBytes
                )
            } finally {
                aligned.recycle()
            }
        }
    }

    fun close() {
        embedder.close()
        detector.close()
    }

    private fun computeMeanLuma(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var sum = 0.0
        for (px in pixels) {
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            sum += 0.299 * r + 0.587 * g + 0.114 * b
        }
        return (sum / pixels.size.coerceAtLeast(1)).toFloat()
    }

    companion object {
        fun floatArrayToBytes(vec: FloatArray): ByteArray {
            val buffer = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in vec) {
                buffer.putFloat(v)
            }
            return buffer.array()
        }

        fun bytesToFloatArray(bytes: ByteArray): FloatArray {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(bytes.size / 4)
            for (i in out.indices) {
                out[i] = buffer.getFloat()
            }
            return out
        }

        fun isStraightEnough(sample: FaceSample): Boolean = abs(sample.eulerZ) <= 25f
    }
}
