package org.posturewearable.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.posturewearable.app.BleClient
import org.posturewearable.app.Demo
import org.posturewearable.app.Protocol
import kotlin.math.abs

data class DeviceState(
    val status: String = "Ready to scan", val ready: Boolean = false, val candidates: List<BleClient.Candidate> = emptyList(),
    val scanning: Boolean = false, val label: String? = null, val rssi: Int? = null, val invalid: Int = 0,
    val cap: Protocol.Capabilities? = null, val settings: Protocol.Settings? = null, val personal: Protocol.Personal? = null,
    val activity: Protocol.Activity? = null,
    val analog: Protocol.Analog? = null, val system: Protocol.System? = null,
    val angles: Map<Int, Protocol.Tilt> = emptyMap(), val metrics: Map<Int, Protocol.Metrics> = emptyMap(),
    val orientations: Map<Int, Protocol.Orientation> = emptyMap(),
    val raw: Map<Int, Protocol.Raw> = emptyMap(), val health: Map<Int, Protocol.Health> = emptyMap(),
    val events: List<String> = emptyList(), val reply: String = "", val canSend: Boolean = false,
    val simulation: Boolean = false, val timeline: List<Protocol.State> = emptyList(),
    val received: Long = 0, val estimatedGaps: Long = 0
) {
    val first: Protocol.Tilt? get() = angles.minByOrNull { it.key }?.value
    val extended get() = cap?.extended == true
}

interface DeviceRepository {
    val state: StateFlow<DeviceState>
    fun send(op: Int, value: Int = 0)
}

class DemoRepository : DeviceRepository {
    private val data = MutableStateFlow(DeviceState(simulation = true))
    override val state: StateFlow<DeviceState> get() = data
    override fun send(op: Int, value: Int) = Unit
    fun step(elapsedMs: Long, scenario: Int) {
        val count = if (scenario == 3 && elapsedMs % 10_000 > 5000) 1 else 2
        val frames = (0 until count).associateWith { id ->
            val generated = Demo.frame(id, elapsedMs)
            when (scenario) {
                1 -> generated.copy(state = Protocol.State.ALERT, pitch = 29.0 - id * 7, deviation = 29.0 - id * 7)
                2 -> generated.copy(state = Protocol.State.MOVING, moving = true)
                else -> generated
            }
        }
        val last = data.value
        val relative = if (count > 1) (frames[0]?.pitch ?: 0.0) - (frames[1]?.pitch ?: 0.0) else null
        val metrics = frames.mapValues { (_, tilt) ->
            Protocol.Metrics(tilt.id, tilt.sequence, tilt.pitch, tilt.roll, relative,
                tilt.pitch?.let { (abs(it) * 3).toInt().coerceAtMost(100) }, 0, 0, (count - 1).takeIf { count > 1 })
        }
        data.value = DeviceState(status = "Simulation running", cap = Demo.capabilities,
            settings = Demo.settings, angles = frames, metrics = metrics, simulation = true,
            timeline = (last.timeline + frames.getValue(0).state).takeLast(120))
    }
}
