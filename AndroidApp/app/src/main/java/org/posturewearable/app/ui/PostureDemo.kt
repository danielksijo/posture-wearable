package org.posturewearable.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.posturewearable.app.data.DeviceState
import org.posturewearable.app.domain.PostureGeometry
import org.posturewearable.app.domain.SensorPose
import org.posturewearable.app.domain.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val sensorColors = listOf(Color(0xFF57E4DB), Color(0xFF86AEFF), Color(0xFFFFBB73), Color(0xFFD8A3FF))
private val stageShape = RoundedCornerShape(20.dp)

@Composable
fun PostureDemo(device: DeviceState, openDevice: () -> Unit, openTraining: () -> Unit) {
    val distances = placementSettings()
    val current = device.orientations.filterValues { it.gravity != null }
    // Each sensor gets a temporary in-memory zero until the wearer captures neutral.
    // Drop that zero when the sensor disappears or a new connection starts.
    val previews = remember(device.label, device.ready, device.simulation) { mutableMapOf<Int, Vec3>() }
    val poses = remember(current, device.metrics, device.angles, device.cap, device.simulation, previews) {
        previews.keys.retainAll(current.keys)
        if (device.cap?.orientationStream == true && !device.simulation) {
            current.values.sortedBy { it.id }.mapNotNull { sample ->
                val gravity = sample.gravity ?: return@mapNotNull null
                val trained = device.metrics[sample.id]
                if (trained != null && trained.sequence == sample.sequence && trained.flexion != null && trained.lateral != null)
                    return@mapNotNull PostureGeometry.fromAngles(sample.id, trained.flexion, trained.lateral, true)
                val preview = previews.getOrPut(sample.id) { gravity }
                PostureGeometry.fromGravity(sample.id, gravity, sample.neutral, preview)
            }
        } else {
            // Older firmware can render the signed trained angles it already sends.
            device.angles.values.sortedBy { it.id }.mapNotNull { tilt ->
                val metrics = device.metrics[tilt.id]
                val flexion = metrics?.flexion ?: return@mapNotNull null
                val lateral = metrics.lateral ?: return@mapNotNull null
                if (!tilt.hasTilt) return@mapNotNull null
                PostureGeometry.fromAngles(tilt.id, flexion, lateral, tilt.calibrated)
            }
        }
    }
    val count = poses.size
    val label = when {
        device.simulation -> "Simulation · $count ${if (count == 1) "sensor" else "sensors"}"
        count == 1 -> "Live · 1 IMU"
        count > 1 -> "Live · $count IMUs"
        else -> device.status
    }
    var yaw by rememberSaveable { mutableDoubleStateOf(-0.55) }
    var elevation by rememberSaveable { mutableDoubleStateOf(0.14) }
    Text(label, style = MaterialTheme.typography.titleMedium)
    if (count == 0) {
        Text(when {
            !device.ready -> "Connect your wearable to see the figure."
            device.cap?.sampling == 0 -> "No IMU is sampling. Check the wiring in Device."
            device.cap?.orientationStream == false -> "Update the ESP32 firmware for live 3D with neutral calibration alone."
            else -> "Hold the wearable steady briefly while the first orientation samples arrive."
        })
        OutlinedButton(onClick = openDevice) { Text("Open Device") }
        return
    }

    val animated = poses.map { pose ->
        key(pose.id) {
            pose.copy(up = smooth(pose.up, "Up"), right = smooth(pose.right, "Right"))
        }
    }
    val description = if (count == 1) "3D stick figure following IMU ${poses.first().id + 1}"
        else "3D spine following ${poses.joinToString { "IMU ${it.id + 1}" }}"
    Stage(animated, yaw, elevation, description, distances) { delta ->
        yaw = (yaw + delta.x * 0.009) % (2.0 * PI)
        elevation = (elevation + delta.y * 0.006).coerceIn(-0.6, 0.85)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { yaw = 0.0; elevation = 0.09 }) { Text("Front") }
        OutlinedButton(onClick = { yaw = -PI / 2; elevation = 0.09 }) { Text("Side") }
        OutlinedButton(onClick = { yaw = -0.55; elevation = 0.14 }) { Text("Angled") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        poses.forEach { pose ->
            val accent = sensorColors[pose.id]
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(8.dp)) { drawCircle(accent) }
                Text("IMU ${pose.id + 1}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    Text("Drag to rotate · Gravity-based tilt", style = MaterialTheme.typography.bodySmall)
    if (!device.simulation && poses.any { !it.calibrated }) {
        Text("Preview relative to the first reading. Capture neutral to align the display with your mount.")
        TextButton(onClick = openTraining) { Text("Capture neutral") }
    }
}

@Composable
private fun smooth(vector: Vec3, label: String): Vec3 {
    val x by animateFloatAsState(vector.x.toFloat(), tween(175), label = "$label X")
    val y by animateFloatAsState(vector.y.toFloat(), tween(175), label = "$label Y")
    val z by animateFloatAsState(vector.z.toFloat(), tween(175), label = "$label Z")
    val distances = placementSettings()
    val current = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
    return if (current.length > 0.001) current.unit() else vector
}

@Composable
private fun Stage(
    poses: List<SensorPose>, yaw: Double, elevation: Double, description: String,
    distances: List<Int>, onOrbit: (Offset) -> Unit
) {
    val orbit by rememberUpdatedState(onOrbit)
    Canvas(Modifier.fillMaxWidth().height(350.dp).clip(stageShape)
        .background(Brush.verticalGradient(listOf(Color(0xFF132438), Color(0xFF070E19))))
        .semantics { contentDescription = description }
        .pointerInput(Unit) {
            detectDragGestures { change, delta ->
                change.consume()
                orbit(delta)
            }
        }) {
        val single = poses.minBy { it.id }
        val scale = size.minDimension / 3.9f
        val focus = 0.44
        fun perspective(p: Vec3): Pair<Offset, Float> {
            val y = p.y - focus
            val lateral = p.x * cos(yaw) - p.z * sin(yaw)
            val depth = p.x * sin(yaw) + p.z * cos(yaw)
            val vertical = y * cos(elevation) - depth * sin(elevation)
            val factor = (5.6 / (5.6 - depth * cos(elevation) - y * sin(elevation))).toFloat()
            return (center + Offset(lateral.toFloat(), -vertical.toFloat()) * (scale * factor)) to factor
        }
        fun line(a: Vec3, b: Vec3, color: Color, width: Float) {
            val (start, near) = perspective(a)
            val (end, far) = perspective(b)
            drawLine(color, start, end, width.dp.toPx() * (near + far) * 0.5f, StrokeCap.Round)
        }
        fun joint(at: Vec3, color: Color, radius: Float = 5f) {
            val (point, depth) = perspective(at)
            drawCircle(color.copy(alpha = 0.22f), radius.dp.toPx() * depth * 1.7f, point)
            drawCircle(color, radius.dp.toPx() * depth, point)
        }
        val floor = -0.79
        for (i in -4..4) {
            val tick = i * 0.31
            val color = Color(0xFF36536D).copy(alpha = if (i == 0) 0.62f else 0.32f)
            line(Vec3(tick, floor, -1.24), Vec3(tick, floor, 1.24), color, 1f)
            line(Vec3(-1.24, floor, tick), Vec3(1.24, floor, tick), color, 1f)
        }
        run {
            val color = sensorColors[single.id]
            val hips = Vec3.Zero
            val lengths = listOf((distances[1]-distances[0])/2.0, (distances[2]-distances[0])/2.0, (distances[2]-distances[1])/2.0)
            val total = poses.sumOf { lengths.getOrElse(it.id) { 1.0 } }
            var shoulders = hips
            for (pose in poses.sortedByDescending { it.id }) {
                val next = shoulders + pose.up * (1.03 * lengths.getOrElse(pose.id) { 1.0 } / total)
                line(shoulders, next, sensorColors[pose.id], 6f)
                joint(next, sensorColors[pose.id])
                shoulders = next
            }
            val limbs = Color(0xFFB9CBDF)
            for (side in listOf(-1.0, 1.0)) {
                val shoulder = shoulders + single.right * (0.32 * side)
                val elbow = shoulder - single.up * 0.37 + single.right * (0.11 * side)
                val hand = elbow - single.up * 0.31 - single.right * (0.045 * side)
                line(shoulders, shoulder, limbs, 3f)
                line(shoulder, elbow, limbs, 3f)
                line(elbow, hand, limbs, 3f)
                val hip = Vec3.X * (side * 0.17)
                val knee = Vec3(side * 0.21, -0.40, 0.04)
                val foot = Vec3(side * 0.24, floor, 0.02)
                line(hips, hip, limbs, 3f)
                line(hip, knee, limbs, 3f)
                line(knee, foot, limbs, 3f)
            }

            joint(shoulders, color)
            line(shoulders, shoulders + single.up * 0.15, limbs, 3f)
            val (head, depth) = perspective(shoulders + single.up * 0.37)
            drawCircle(Color(0xFF182D42), scale * 0.22f * depth, head)
            drawCircle(limbs, scale * 0.22f * depth, head, style = Stroke(2.5.dp.toPx()))
        }
    }
}
