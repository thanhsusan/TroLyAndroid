package vn.asis.feature.face

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class FaceDetectorWrapper {

    @Volatile
    private var detector: FaceDetector? = null

    private fun ensureDetector(): FaceDetector {
        detector?.let { return it }
        synchronized(this) {
            detector?.let { return it }
            val options = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setMinFaceSize(0.15f)
                .build()
            return FaceDetection.getClient(options).also { detector = it }
        }
    }

    suspend fun detectLargest(bitmap: Bitmap): Face? {
        val image = InputImage.fromBitmap(bitmap, 0)
        val faces = suspendCancellableCoroutine<List<Face>> { cont ->
            ensureDetector().process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { exc ->
                    if (cont.isActive) cont.resumeWithException(exc)
                }
        }
        return faces.maxByOrNull { face ->
            face.boundingBox.width().toLong() * face.boundingBox.height().toLong()
        }
    }

    fun close() {
        synchronized(this) {
            runCatching { detector?.close() }
            detector = null
        }
    }
}
