package com.pushupcoach.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult

/** One body point. x and y are 0..1 relative to the image. */
data class Joint(val x: Float, val y: Float, val visibility: Float)

/** One detected body: 33 joints plus the size of the image they refer to. */
data class PoseFrame(val joints: List<Joint>, val imageWidth: Int, val imageHeight: Int)

class PoseDetector(
    context: Context,
    private val onResult: (PoseFrame?) -> Unit
) {
    private var landmarker: PoseLandmarker? = null

    /** Null if everything loaded fine, otherwise a readable error. */
    var initError: String? = null
        private set

    init {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("pose_landmarker_lite.task")
                .build()
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumPoses(1)
                .setMinPoseDetectionConfidence(0.5f)
                .setMinPosePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { result: PoseLandmarkerResult, input: MPImage ->
                    handleResult(result, input.width, input.height)
                }
                .setErrorListener { error: RuntimeException ->
                    initError = "Detection error: ${error.message}"
                }
                .build()
            landmarker = PoseLandmarker.createFromOptions(context, options)
        } catch (e: Exception) {
            initError = "Could not load pose model: ${e.message}"
        }
    }

    private fun handleResult(result: PoseLandmarkerResult, width: Int, height: Int) {
        val first = result.landmarks().firstOrNull()
        if (first == null) {
            onResult(null)
            return
        }
        val joints = first.map { lm ->
            Joint(lm.x(), lm.y(), lm.visibility().orElse(1f))
        }
        onResult(PoseFrame(joints, width, height))
    }

    fun analyze(imageProxy: ImageProxy, isFrontCamera: Boolean) {
        val lm = landmarker
        if (lm == null) {
            imageProxy.close()
            return
        }
        val rotation = imageProxy.imageInfo.rotationDegrees
        val w = imageProxy.width
        val h = imageProxy.height
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        imageProxy.use { bitmap.copyPixelsFromBuffer(it.planes[0].buffer) }

        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
            if (isFrontCamera) {
                postScale(-1f, 1f, w / 2f, h / 2f)
            }
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, w, h, matrix, true)
        val mpImage = BitmapImageBuilder(upright).build()
        try {
            lm.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            initError = "Detection error: ${e.message}"
        }
    }

    fun close() {
        landmarker?.close()
        landmarker = null
    }
}
