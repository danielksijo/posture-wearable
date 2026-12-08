package org.posturewearable.app.domain

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Double) = Vec3(x * scale, y * scale, z * scale)
    fun dot(other: Vec3) = x * other.x + y * other.y + z * other.z
    fun cross(other: Vec3) = Vec3(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x)
    val length get() = sqrt(dot(this))
    fun unit() = this * (1.0 / length)

    companion object {
        val Zero = Vec3(0.0, 0.0, 0.0)
        val X = Vec3(1.0, 0.0, 0.0)
        val Y = Vec3(0.0, 1.0, 0.0)
        val Z = Vec3(0.0, 0.0, 1.0)
    }
}

data class SensorPose(val id: Int, val up: Vec3, val right: Vec3, val calibrated: Boolean)
data class SpineSegment(val id: Int, val start: Vec3, val end: Vec3)

object PostureGeometry {
    fun fromGravity(id: Int, gravity: Vec3, neutral: Vec3?, preview: Vec3): SensorPose? {
        val up = neutral ?: preview
        val axis = gravity.cross(up)
        val alignment = gravity.dot(up).coerceIn(-1.0, 1.0)
        // The rotation axis is ambiguous for opposite gravity vectors.
        if (alignment < -0.999) return null
        val padRight = if (abs(up.x) < 0.95) Vec3.X else Vec3.Z
        val right = (padRight - up * padRight.dot(up)).unit()
        val forward = right.cross(up)
        // Shortest rotation from the observed gravity to neutral, expressed in the
        // calibrated mount's lateral, upright and forward coordinate frame.
        fun rotate(vector: Vec3): Vec3 {
            val cross = axis.cross(vector)
            val rotated = vector + cross + axis.cross(cross) * (1.0 / (1.0 + alignment))
            return Vec3(rotated.dot(right), rotated.dot(up), rotated.dot(forward))
        }
        return SensorPose(id, rotate(up), rotate(right), neutral != null)
    }

    fun fromAngles(id: Int, flexion: Double, lateral: Double, calibrated: Boolean): SensorPose {
        val f = Math.toRadians(flexion)
        val l = Math.toRadians(lateral)
        return SensorPose(id, Vec3(sin(l) * cos(f), cos(l) * cos(f), sin(f)),
            Vec3(cos(l), -sin(l), 0.0), calibrated)
    }

    fun spine(poses: List<SensorPose>): List<SpineSegment> {
        var lower = Vec3.Zero
        // Slots run from neck to lower back. Build from the lowest visible anchor.
        return poses.sortedByDescending { it.id }.map { pose ->
            val upper = lower + pose.up * 0.61
            SpineSegment(pose.id, lower, upper).also { lower = upper }
        }
    }
}
