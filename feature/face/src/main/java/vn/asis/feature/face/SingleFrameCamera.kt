package vn.asis.feature.face

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vn.asis.core.common.AsisLog
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class SingleFrameCamera(context: Context) {

    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val frontCameraId: String? = findCameraId(CameraCharacteristics.LENS_FACING_FRONT)
    private val backCameraId: String? = findCameraId(CameraCharacteristics.LENS_FACING_BACK)

    @Volatile
    private var frontCameraBusy: Boolean = false

    @Volatile
    private var backCameraBusy: Boolean = false

    @Volatile
    private var callbackRegistered: Boolean = false

    private val availabilityCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            if (cameraId == frontCameraId) frontCameraBusy = false
            if (cameraId == backCameraId) backCameraBusy = false
        }

        override fun onCameraUnavailable(cameraId: String) {
            if (cameraId == frontCameraId) frontCameraBusy = true
            if (cameraId == backCameraId) backCameraBusy = true
        }
    }

    init {
        registerAvailability()
    }

    private fun registerAvailability() {
        if (frontCameraId == null && backCameraId == null) return
        val mgr = cameraManager ?: return
        if (callbackRegistered) return
        runCatching {
            mgr.registerAvailabilityCallback(availabilityCallback, mainHandler)
            callbackRegistered = true
            AsisLog.i("SingleFrameCamera monitoring front=$frontCameraId back=$backCameraId")
        }.onFailure {
            AsisLog.w("Failed to register camera availability callback", it)
        }
    }

    suspend fun capture(
        owner: LifecycleOwner,
        timeoutMs: Long = 4000L,
        useBackCamera: Boolean = false
    ): Bitmap? {
        registerAvailability()
        if (!useBackCamera && frontCameraBusy) {
            AsisLog.i("Face scan skipped: front camera busy")
            return null
        }
        if (useBackCamera && backCameraBusy) {
            AsisLog.i("Back camera capture skipped: camera busy")
            return null
        }

        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "asis-single-frame-cam").apply { isDaemon = true }
        }
        var provider: ProcessCameraProvider? = null
        var analysis: ImageAnalysis? = null

        return try {
            val deferred = CompletableDeferred<Bitmap?>()
            val frameCounter = AtomicInteger(0)
            val captured = AtomicBoolean(false)

            val boundAnalysis = withContext(Dispatchers.Main) {
                val p = ProcessCameraProvider.getInstance(appContext).await(appContext)
                provider = p
                val selector = when {
                    useBackCamera && p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> {
                        AsisLog.w("Device has no suitable camera (useBackCamera=$useBackCamera)")
                        return@withContext null
                    }
                }

                val imgAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                imgAnalysis.setAnalyzer(executor) { imageProxy ->
                    try {
                        val n = frameCounter.incrementAndGet()
                        if (n <= SKIP_WARMUP_FRAMES) {
                            return@setAnalyzer
                        }
                        if (!captured.compareAndSet(false, true)) {
                            return@setAnalyzer
                        }
                        val raw = imageProxy.toBitmap()
                        val deg = imageProxy.imageInfo.rotationDegrees
                        val rotated = if (deg != 0) {
                            val matrix = Matrix().apply { postRotate(deg.toFloat()) }
                            val result = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                            if (result !== raw) {
                                raw.recycle()
                            }
                            result
                        } else {
                            raw
                        }
                        deferred.complete(rotated)
                    } catch (t: Throwable) {
                        AsisLog.w("SingleFrameCamera analyzer error", t)
                        if (!deferred.isCompleted) {
                            deferred.complete(null)
                        }
                    } finally {
                        imageProxy.close()
                    }
                }

                analysis = imgAnalysis
                p.bindToLifecycle(owner, selector, imgAnalysis)
                imgAnalysis
            }

            if (boundAnalysis == null) {
                return null
            }

            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
        } catch (t: Throwable) {
            AsisLog.w("SingleFrameCamera capture failed", t)
            null
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching {
                    val a = analysis
                    if (a != null) {
                        provider?.unbind(a)
                    }
                }
            }
            runCatching { executor.shutdownNow() }
        }
    }

    fun release() {
        if (callbackRegistered) {
            runCatching { cameraManager?.unregisterAvailabilityCallback(availabilityCallback) }
            callbackRegistered = false
        }
    }

    private fun findCameraId(lensFacing: Int): String? {
        val mgr = cameraManager ?: return null
        return runCatching {
            mgr.cameraIdList.firstOrNull { id ->
                val facing = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                facing == lensFacing
            }
        }.getOrNull()
    }

    private suspend fun <T> ListenableFuture<T>.await(context: Context): T {
        return suspendCancellableCoroutine { cont ->
            addListener(
                {
                    try {
                        if (cont.isActive) cont.resume(get())
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
        }
    }

    companion object {
        private const val SKIP_WARMUP_FRAMES = 6
    }
}
