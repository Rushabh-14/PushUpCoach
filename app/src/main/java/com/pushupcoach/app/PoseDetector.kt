package com.pushupcoach.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult

/**
 * Set to false if the app ever crashes when it opens.
 * true  = try the phone's graphics chip (faster), fall back to CPU if it fails.
 * false = always use the CPU.
 */
private const val USE_GPU = false

/** One body point. x and y are 0..1 relative to the image. */
data class Joint(val x: Float, val y: Float, val visibility: Float)

/** One detected body: 33 joints, the image size, and speed info. */
data class PoseFrame(
    val joints: List<Joint>,
    val imageWidth: Int,
    val imageHeight: Int,
    val latencyMs: Long = 0,
    val fps: Int = 0
)

class PoseDetector(
    context: Context,
    private val onResult: (PoseFrame?) -> Unit
) {
    private var landmarker: PoseLandmarker? = null
    private var reusableBitmap: Bitmap? = null

    // Used only from the result thread, to smooth shaky joints.
    private var previousJoints: List<Joint>? = null
    private var lastResultTime = 0L
    private var smoothedFps = 0f

    /** "GPU" or "CPU" once loaded. */
    var delegateName: String = "?"
        private set

    /** Null if everything is fine, otherwise a readable error. */
    var initError: String? = null
        private set

    init {
        try {
            landmarker = if (USE_GPU) {
                try {
                    delegateName = "GPU"
                    build(context, Delegate.GPU)
                } catch (e: Exception) {
                    delegateName = "CPU"
                    build(context, Delegate.CPU)
                }
            } else {
                delegateName = "CPU"
                build(context, Delegate.CPU)
            }
        } catch (e: Exception) {
            initError = "Could not load pose model: ${e.message}"
        }
    }

    private fun build(context: Context, delegate: Delegate): PoseLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath("pose_landmarker_lite.task")
            .setDelegate(delegate)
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
        return PoseLandmarker.createFromOptions(context, options)
    }

    private fun handleResult(result: PoseLandmarkerResult, width: Int, height: Int) {
        val now = SystemClock.uptimeMillis()
        if (lastResultTime != 0L) {
            val instant = 1000f / (now - lastResultTime).coerceAtLeast(1)
            smoothedFps = if (smoothedFps == 0f) instant else smoothedFps * 0.9f + instant * 0.1f
        }
        lastResultTime = now

        val first = result.landmarks().firstOrNull()
        if (first == null) {
            previousJoints = null
            onResult(null)
            return
        }
        val raw = first.map { lm -> Joint(lm.x(), lm.y(), lm.visibility().orElse(1f)) }

        // Light smoothing: blend each joint with where it was a moment ago.
        val prev = previousJoints
        val joints = if (prev == null || prev.size != raw.size) {
            raw
        } else {
            val a = 0.65f
            raw.mapIndexed { i, j ->
                Joint(
                    prev[i].x + a * (j.x - prev[i].x),
                    prev[i].y + a * (j.y - prev[i].y),
                    j.visibility
                )
            }
        }
        previousJoints = joints

        onResult(
            PoseFrame(
                joints = joints,
                imageWidth = width,
                imageHeight = height,
                latencyMs = now - result.timestampMs(),
                fps = smoothedFps.toInt()
            )
        )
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

        // Reuse one bitmap instead of making a new one every frame.
        var bitmap = reusableBitmap
        if (bitmap == null || bitmap.width != w || bitmap.height != h) {
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            reusableBitmap = bitmap
        }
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
