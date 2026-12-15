package vn.asis.feature.face

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import vn.asis.core.common.AsisLog
import vn.asis.core.data.FaceEmbeddingDao
import vn.asis.core.data.FaceEmbeddingEntity
import vn.asis.core.data.MemberDao
import vn.asis.core.data.PendingFaceDao
import vn.asis.core.data.PendingFaceEntity
import vn.asis.core.data.SettingsRepository
import java.util.Locale

class FaceScanScheduler(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val memberDao: MemberDao,
    private val embeddingDao: FaceEmbeddingDao,
    private val pendingFaceDao: PendingFaceDao,
    private val pipeline: FacePipeline,
    private val matcher: FaceMatcher,
    private val camera: SingleFrameCamera,
    private val tracker: PresenceTracker,
    private val isAssistantBusy: () -> Boolean = { false },
    private val onMemberChanged: (Long) -> Unit
) {

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val scanMutex = Mutex()

    private var periodicJob: Job? = null
    private var unlockJob: Job? = null
    private var receiverRegistered = false

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_USER_PRESENT) return
            unlockJob?.cancel()
            unlockJob = scope.launch(Dispatchers.Default) {
                delay(1200L)
                scanNow(reason = "unlock", force = false)
            }
        }
    }

    fun start() {
        if (!receiverRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    unlockReceiver,
                    IntentFilter(Intent.ACTION_USER_PRESENT),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                receiverRegistered = true
            }.onFailure {
                AsisLog.w("Failed to register USER_PRESENT receiver", it)
            }
        }

        periodicJob?.cancel()
        periodicJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val intervalMin = settings.faceScanIntervalMin.first().coerceAtLeast(1)
                delay(intervalMin * 60_000L)
                scanNow(reason = "periodic", force = false)
            }
        }
        AsisLog.i("FaceScanScheduler started")
    }

    suspend fun scanNow(reason: String, force: Boolean = false) {
        if (!force && isAssistantBusy()) {
            return
        }
        if (!force && !settings.faceRecognitionEnabled.first()) {
            return
        }
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPerm) {
            if (force) AsisLog.w("Face scan [$reason] skipped: missing CAMERA permission")
            return
        }

        val interactive = powerManager?.isInteractive ?: true
        if (!force && !interactive) {
            return
        }

        if (!force && embeddingDao.countAll() == 0 && !settings.collectUnknownFaces.first()) {
            return
        }

        if (!scanMutex.tryLock()) {
            return
        }

        try {
            val startMs = SystemClock.elapsedRealtime()
            val bitmap = camera.capture(owner)
            if (bitmap == null) {
                val elapsed = SystemClock.elapsedRealtime() - startMs
                AsisLog.i("Face scan [$reason] skipped or no frame ms=$elapsed")
                return
            }

            val sample = try {
                pipeline.process(bitmap)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - startMs

            if (sample == null || !sample.faceFound) {
                tracker.onUnknown()
                AsisLog.i("Face scan [$reason] faces=0 top1=none:0.00 top2=0.00 decision=unknown ms=$elapsed")
                return
            }

            val result = matcher.match(sample.embedding)
            val top1Name = result.top1MemberId?.let { id -> memberDao.getById(id)?.name } ?: "none"
            val top1Str = String.format(Locale.US, "%.2f", result.top1)
            val top2Str = String.format(Locale.US, "%.2f", result.top2)

            if (result.memberId != null) {
                val prevId = tracker.activeMemberId()
                tracker.onRecognized(result.memberId)
                AsisLog.i(
                    "Face scan [$reason] faces=1 top1=$top1Name:$top1Str top2=$top2Str decision=${result.memberId} ms=$elapsed"
                )
                tryAutoLearn(
                    memberId = result.memberId,
                    sample = sample,
                    top1 = result.top1,
                    top2 = result.top2
                )
                if (prevId != result.memberId) {
                    onMemberChanged(result.memberId)
                }
            } else {
                tracker.onUnknown()
                AsisLog.i(
                    "Face scan [$reason] faces=1 top1=$top1Name:$top1Str top2=$top2Str decision=unknown ms=$elapsed"
                )
                collectUnknownSampleIfEligible(
                    sample = sample,
                    closestMemberName = if (result.top1MemberId != null && top1Name != "none") top1Name else null,
                    closestScore = result.top1
                )
            }
        } catch (t: Throwable) {
            AsisLog.w("Face scan [$reason] error", t)
        } finally {
            scanMutex.unlock()
        }
    }

    private suspend fun tryAutoLearn(
        memberId: Long,
        sample: FaceSample,
        top1: Float,
        top2: Float
    ) {
        if (top1 < FaceMatcher.T_HIGH || (top1 - top2) < FaceMatcher.MARGIN_HIGH) return
        if (sample.quality < 0.18f || !FacePipeline.isStraightEnough(sample)) return

        val bucket = sample.lightingBucket.name
        val bucketList = embeddingDao.byMemberAndBucket(memberId, bucket)
        val maxBucketSim = bucketList.maxOfOrNull { existing ->
            val vec = FacePipeline.bytesToFloatArray(existing.vector)
            if (vec.size == sample.embedding.size) matcher.cosine(sample.embedding, vec) else 0f
        } ?: 0f
        if (maxBucketSim > FaceMatcher.DUPLICATE_COSINE_THRESHOLD) {
            return
        }

        val autoList = bucketList.filter { it.source == "AUTO" }
        if (autoList.size >= FaceMatcher.MAX_AUTO_PER_BUCKET) {
            val lowestQualityAuto = autoList.minByOrNull { it.quality }
            val victim = if (lowestQualityAuto != null && lowestQualityAuto.quality < sample.quality) {
                lowestQualityAuto
            } else {
                autoList.first()
            }
            embeddingDao.deleteById(victim.id)
        }

        embeddingDao.insert(
            FaceEmbeddingEntity(
                memberId = memberId,
                vector = FacePipeline.floatArrayToBytes(sample.embedding),
                dim = sample.embedding.size,
                lightingBucket = bucket,
                meanLuma = sample.meanLuma,
                source = "AUTO",
                quality = sample.quality
            )
        )
        matcher.invalidate()
        AsisLog.i(
            "Auto-learned face sample member=$memberId bucket=$bucket top1=${String.format(Locale.US, "%.2f", top1)}"
        )
    }

    private suspend fun collectUnknownSampleIfEligible(
        sample: FaceSample,
        closestMemberName: String?,
        closestScore: Float
    ) {
        if (!settings.collectUnknownFaces.first()) return
        if (sample.quality < 0.16f || !FacePipeline.isStraightEnough(sample)) return
        if (sample.thumbnailJpeg.isEmpty()) return

        val existing = pendingFaceDao.getAll()
        val maxPendingSim = existing.maxOfOrNull { pending ->
            val vec = FacePipeline.bytesToFloatArray(pending.vector)
            if (vec.size == sample.embedding.size) matcher.cosine(sample.embedding, vec) else 0f
        } ?: 0f

        if (maxPendingSim < 0.88f) {
            pendingFaceDao.insert(
                PendingFaceEntity(
                    thumbnailJpeg = sample.thumbnailJpeg,
                    vector = FacePipeline.floatArrayToBytes(sample.embedding),
                    dim = sample.embedding.size,
                    lightingBucket = sample.lightingBucket.name,
                    meanLuma = sample.meanLuma,
                    quality = sample.quality,
                    closestMemberName = closestMemberName,
                    closestScore = closestScore
                )
            )
            pendingFaceDao.trimOldest(MAX_PENDING_FACES)
            AsisLog.i(
                "Collected unknown face pending sample quality=${String.format(Locale.US, "%.2f", sample.quality)}"
            )
        }
    }

    fun stop() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(unlockReceiver) }
            receiverRegistered = false
        }
        unlockJob?.cancel()
        periodicJob?.cancel()
        camera.release()
        pipeline.close()
        AsisLog.i("FaceScanScheduler stopped")
    }

    companion object {
        private const val MAX_PENDING_FACES = 20
    }
}
