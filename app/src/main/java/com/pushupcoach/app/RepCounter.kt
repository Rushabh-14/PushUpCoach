package com.pushupcoach.app

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

/** Everything the screen needs to show about the current workout. */
data class RepState(
    val reps: Int = 0,
    val partialReps: Int = 0,
    val elbowAngle: Int? = null,
    val message: String = "Get into push-up position (side view)"
)

/**
 * Counts push-ups from body joints.
 * Pure logic: no camera or UI code, so it can be reused on web and iOS later.
 */
class RepCounter {

    companion object {
        const val UP_ANGLE = 150f     // arms nearly straight
        const val DOWN_ANGLE = 100f   // elbows bent enough to count as "down"
        const val MIN_VISIBILITY = 0.5f
        const val MAX_BODY_TILT = 45f // body must be roughly horizontal
    }

    private var reps = 0
    private var partials = 0
    private var inRep = false
    private var reachedBottom = false
    private var lastMessage = "Get into push-up position (side view)"

    @Synchronized
    fun reset() {
        reps = 0
        partials = 0
        inRep = false
        reachedBottom = false
        lastMessage = "Get into push-up position (side view)"
    }

    @Synchronized
    fun update(frame: PoseFrame?): RepState {
        if (frame == null) return lost("No body detected")

        // Pick the arm/side the camera sees best.
        val left = listOf(11, 13, 15, 23)
        val right = listOf(12, 14, 16, 24)
        val leftVis = left.mapNotNull { frame.joints.getOrNull(it)?.visibility }.average()
        val rightVis = right.mapNotNull { frame.joints.getOrNull(it)?.visibility }.average()
        val side = if (leftVis >= rightVis) left else right

        val shoulder = frame.joints.getOrNull(side[0])
        val elbow = frame.joints.getOrNull(side[1])
        val wrist = frame.joints.getOrNull(side[2])
        val hip = frame.joints.getOrNull(side[3])
        if (shoulder == null || elbow == null || wrist == null || hip == null ||
            listOf(shoulder, elbow, wrist, hip).any { it.visibility < MIN_VISIBILITY }
        ) {
            return lost("Show your full side: shoulder, elbow, wrist and hip")
        }

        val w = frame.imageWidth.toFloat()
        val h = frame.imageHeight.toFloat()

        // Is the body roughly horizontal (like in a push-up)?
        val dx = (hip.x - shoulder.x) * w
        val dy = (hip.y - shoulder.y) * h
        val tilt = Math.toDegrees(atan2(abs(dy), abs(dx)).toDouble()).toFloat()
        if (tilt > MAX_BODY_TILT) {
            return lost("Lie in push-up position, phone to your side")
        }

        val angle = angleAt(shoulder, elbow, wrist, w, h)

        if (!inRep && angle < UP_ANGLE) {
            inRep = true
            reachedBottom = false
            lastMessage = "Going down..."
        }
        if (inRep) {
            if (angle < DOWN_ANGLE && !reachedBottom) {
                reachedBottom = true
                lastMessage = "Good depth! Now push up"
            }
            if (angle > UP_ANGLE) {
                if (reachedBottom) {
                    reps++
                    lastMessage = "Rep $reps counted"
                } else {
                    partials++
                    lastMessage = "Partial rep: go lower"
                }
                inRep = false
                reachedBottom = false
            }
        }
        if (!inRep && lastMessage.startsWith("Going")) lastMessage = "Ready"

        return RepState(reps, partials, angle.toInt(), lastMessage)
    }

    private fun lost(message: String): RepState {
        inRep = false
        reachedBottom = false
        return RepState(reps, partials, null, message)
    }

    /** Angle at joint b between points a-b-c, in degrees. */
    private fun angleAt(a: Joint, b: Joint, c: Joint, w: Float, h: Float): Float {
        val v1x = (a.x - b.x) * w
        val v1y = (a.y - b.y) * h
        val v2x = (c.x - b.x) * w
        val v2y = (c.y - b.y) * h
        val len = sqrt(v1x * v1x + v1y * v1y) * sqrt(v2x * v2x + v2y * v2y)
        if (len == 0f) return 180f
        val cos = ((v1x * v2x + v1y * v2y) / len).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cos).toDouble()).toFloat()
    }
}
