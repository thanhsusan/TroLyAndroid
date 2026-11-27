package vn.asis.feature.face

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

object FaceAligner {

    fun align(bitmap: Bitmap, face: Face, targetSize: Int = 112): Bitmap {
        val box = face.boundingBox
        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position

        val rotateDeg = if (leftEye != null && rightEye != null) {
            // Order eyes left-to-right on screen so mirrored front-camera frames never flip 180 deg.
            val (screenLeft, screenRight) = if (leftEye.x <= rightEye.x) {
                leftEye to rightEye
            } else {
                rightEye to leftEye
            }
            val dx = (screenRight.x - screenLeft.x).toDouble()
            val dy = (screenRight.y - screenLeft.y).toDouble()
            -Math.toDegrees(atan2(dy, dx)).toFloat()
        } else {
            -face.headEulerAngleZ
        }

        val rawSide = 1.15f * max(box.width(), box.height()).coerceAtLeast(16)
        val clampedSide = min(rawSide, min(bitmap.width, bitmap.height).toFloat()).coerceAtLeast(16f)
        val half = clampedSide / 2f
        val cx = box.exactCenterX().coerceIn(half, (bitmap.width - half).coerceAtLeast(half))
        val cy = box.exactCenterY().coerceIn(half, (bitmap.height - half).coerceAtLeast(half))

        val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)

        val scale = targetSize.toFloat() / clampedSide
        val matrix = Matrix().apply {
            postTranslate(-cx, -cy)
            postRotate(rotateDeg)
            postScale(scale, scale)
            postTranslate(targetSize / 2f, targetSize / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bitmap, matrix, paint)
        return out
    }
}
