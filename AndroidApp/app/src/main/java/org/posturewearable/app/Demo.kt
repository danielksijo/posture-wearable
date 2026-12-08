package org.posturewearable.app

import kotlin.math.abs
import kotlin.math.sin

object Demo {
    val capabilities = Protocol.Capabilities(
        3, 1, 1, 3, 3, 3, 3, 0, 0, false, 0, 0, 0, "Demo", 0
    )
    val settings = Protocol.Settings(1500, 2500, 20, 200, 3000, 15000)

    fun frame(id: Int, elapsedMs: Long): Protocol.Tilt {
        val seconds = elapsedMs / 1000.0
        val cycle = seconds % 20
        val moving = cycle in 6.0..7.5 || cycle in 14.0..15.0
        val pitch = if (cycle in 7.5..14.0) 27.0 - id * 5 else 3.0 * sin(seconds) + id
        val state = when {
            moving -> Protocol.State.MOVING
            cycle in 10.0..14.0 -> Protocol.State.ALERT
            cycle in 7.5..10.0 -> Protocol.State.PENDING
            else -> Protocol.State.NEUTRAL
        }
        return Protocol.Tilt(id, (elapsedMs / 200 % 65536).toInt(), elapsedMs,
            true, true, moving, 0.0, pitch, abs(pitch), state)
    }
}

