package vn.asis.feature.face

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import vn.asis.core.common.AsisLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.sqrt

class FaceEmbedder(context: Context) {

    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "asis-face-embedder").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var interpreter: Interpreter? = null
    private var batchSize: Int = 1
    private var inputHeight: Int = DEFAULT_INPUT_SIZE
    private var inputWidth: Int = DEFAULT_INPUT_SIZE
    private var outputDim: Int = DEFAULT_EMBEDDING_DIM

    suspend fun inputSize(): Int = withContext(dispatcher) {
        ensureLoaded()
        inputWidth
    }

    suspend fun embed(alignedBitmap: Bitmap): FloatArray = withContext(dispatcher) {
        val tflite = ensureLoaded()
        val prepared = if (alignedBitmap.width == inputWidth && alignedBitmap.height == inputHeight) {
            alignedBitmap
        } else {
            Bitmap.createScaledBitmap(alignedBitmap, inputWidth, inputHeight, true)
        }

        val pixelCount = inputWidth * inputHeight
        val pixels = IntArray(pixelCount)
        prepared.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        if (prepared !== alignedBitmap) {
            prepared.recycle()
        }

        val inputBuffer = ByteBuffer.allocateDirect(batchSize * pixelCount * 3 * 4)
            .order(ByteOrder.nativeOrder())

        for (b in 0 until batchSize) {
            for (i in 0 until pixelCount) {
                val px = pixels[i]
                val r = ((px shr 16) and 0xFF)
                val g = ((px shr 8) and 0xFF)
                val bl = (px and 0xFF)
                inputBuffer.putFloat((r - 127.5f) / 128f)
                inputBuffer.putFloat((g - 127.5f) / 128f)
                inputBuffer.putFloat((bl - 127.5f) / 128f)
            }
        }
        inputBuffer.rewind()

        val outputArray = Array(batchSize) { FloatArray(outputDim) }
        tflite.run(inputBuffer, outputArray)

        l2Normalize(outputArray[0])
    }

    private fun ensureLoaded(): Interpreter {
        interpreter?.let { return it }

        val bytes = appContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        val modelBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        modelBuffer.put(bytes)
        modelBuffer.rewind()

        val options = Interpreter.Options().apply {
            setNumThreads(2)
        }
        val created = Interpreter(modelBuffer, options)
        val inShape = created.getInputTensor(0).shape()
        val outShape = created.getOutputTensor(0).shape()

        require(inShape.size == 4 && inShape[3] == 3) {
            "Unexpected FaceEmbedder input shape: ${inShape.contentToString()}"
        }
        require(outShape.size == 2) {
            "Unexpected FaceEmbedder output shape: ${outShape.contentToString()}"
        }

        batchSize = inShape[0].coerceAtLeast(1)
        inputHeight = inShape[1]
        inputWidth = inShape[2]
        outputDim = outShape[1]
        interpreter = created

        AsisLog.i(
            "FaceEmbedder loaded input=${inShape.contentToString()} output=${outShape.contentToString()}"
        )
        return created
    }

    fun close() {
        executor.execute {
            runCatching { interpreter?.close() }
            interpreter = null
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) {
            sumSq += v * v
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm > 1e-6f) {
            for (i in vec.indices) {
                vec[i] = vec[i] / norm
            }
        }
        return vec
    }

    companion object {
        private const val MODEL_ASSET = "mobilefacenet.tflite"
        private const val DEFAULT_INPUT_SIZE = 112
        private const val DEFAULT_EMBEDDING_DIM = 192
    }
}
