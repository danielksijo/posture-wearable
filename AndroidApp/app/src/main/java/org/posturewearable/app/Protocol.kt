package org.posturewearable.app

import java.util.UUID
import org.posturewearable.app.domain.Vec3

object Protocol {
    const val VERSION = 1
    const val FRAME_SIZE = 20
    const val SLOT_COUNT = 4
    val SERVICE: UUID = UUID.fromString("449c0000-7abc-4a13-846b-4c971d33c120")
    val MANIFEST: UUID = UUID.fromString("449c0001-7abc-4a13-846b-4c971d33c120")
    val STREAM: UUID = UUID.fromString("449c0002-7abc-4a13-846b-4c971d33c120")
    val CONTROL: UUID = UUID.fromString("449c0003-7abc-4a13-846b-4c971d33c120")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val QUERY = 1
    const val CALIBRATE = 2
    const val SET_THRESHOLD = 3
    const val SET_DWELL = 4
    const val SET_FEEDBACK = 5
    const val SELECT_PROFILE = 6
    const val TRAIN_NEUTRAL = 7
    const val TRAIN_BOW = 8
    const val SET_TIME = 9
    const val QUIET_START = 10
    const val QUIET_END = 11
    const val IDENTIFY = 12
    const val FORGET = 13
    const val RESET = 14
    const val ACKNOWLEDGE = 15
    const val OK = 0
    const val ACCEPTED = 1

    sealed interface Frame
    data class Capabilities(
        val supportedBuses: Int, val configuredBuses: Int, val readyBuses: Int,
        val configured: Int, val detected: Int, val sampling: Int,
        val calibrated: Int, val fault: Int, val calibrating: Int, val storage: Boolean,
        val optionalSupported: Int, val optionalConfigured: Int, val optionalOperational: Int,
        val firmware: String, val faultBuses: Int
    ) : Frame {
        fun slot(mask: Int, id: Int) = mask and (1 shl id) != 0
        val extended get() = firmware.split('.').mapNotNull { it.toIntOrNull() }.let {
            it.size == 3 && (it[0] > 1 || it[0] == 1 && it[1] >= 1)
        }
        val orientationStream get() = firmware.split('.').mapNotNull { it.toIntOrNull() }.let {
            it.size == 3 && (it[0] > 1 || it[0] == 1 && (it[1] > 1 || it[1] == 1 && it[2] >= 1))
        }
    }
    enum class State(val label: String) {
        UNKNOWN("Posture unavailable"), NEUTRAL("Within your baseline"),
        PENDING("Tilt detected"), ALERT("Sustained tilt"), MOVING("Moving")
    }
    data class Tilt(
        val id: Int, val sequence: Int, val uptimeMs: Long, val hasTilt: Boolean,
        val calibrated: Boolean, val moving: Boolean, val roll: Double?, val pitch: Double?,
        val deviation: Double?, val state: State
    ) : Frame
    data class Orientation(val id: Int, val sequence: Int, val gravity: Vec3?, val neutral: Vec3?) : Frame
    data class Raw(val id: Int, val sequence: Int, val axes: List<Int>) : Frame
    data class Health(
        val id: Int, val bus: Int, val address: Int, val sda: Int?, val scl: Int?,
        val ad0: Int, val errors: Long, val probed: Boolean
    ) : Frame
    data class Result(val op: Int, val token: Int, val code: Int, val slots: Int, val profile: Int = 0) : Frame {
        fun message() = when (code) {
            0 -> when (op) {
                CALIBRATE, TRAIN_NEUTRAL -> "Neutral baseline saved on the wearable"
                TRAIN_BOW -> "Forward training saved on the wearable"
                else -> "Wearable confirmed"
            }
            1 -> "Calibrating. Stay still in your neutral position."
            2 -> "Calibration is already running"
            3 -> "Wearable rejected the command or value"
            4 -> "Connect at least one working MPU6050"
            5 -> "Calibration timed out. Hold still for three seconds and try again."
            6 -> "A selected sensor stopped sampling. Check its wiring and retry."
            7 -> "Wearable could not save to flash"
            8 -> "Forward training needs a clear change from neutral (8–75°) at each included sensor"
            9 -> "This action needs configured hardware"
            else -> "Device response code $code"
        }
    }
    data class Settings(
        val thresholdCdeg: Int, val dwellMs: Int, val sampleMs: Int,
        val streamMs: Int, val calibrationMs: Int, val timeoutMs: Int
    ) : Frame
    data class Personal(
        val feedback: Int, val active: Int, val masks: List<Int>, val quietStart: Int,
        val quietEnd: Int, val hardware: Int, val modelVersion: Int, val clock: Boolean, val training: Int?
    ) : Frame
    data class Metrics(
        val id: Int, val sequence: Int, val flexion: Double?, val lateral: Double?, val slouch: Double?,
        val similarity: Int?, val profile: Int, val upper: Int?, val lower: Int?
    ) : Frame
    data class Activity(val weights: Int, val steps: Long, val activeSeconds: Long, val bends: Long, val runs: Long) : Frame
    data class Analog(val flex: List<Int?>, val batteryMv: Int?, val batteryPercent: Int?, val low: Boolean) : Frame
    data class System(val reset: Int, val watchdog: Boolean, val boots: Long, val heap: Long, val misses: Long, val uptime: Long) : Frame

    fun command(op: Int, token: Int, value: Int = 0): ByteArray {
        require(op in QUERY..16 && token in 1..255 && value in 0..65535)
        return byteArrayOf(VERSION.toByte(), op.toByte(), token.toByte(), 0,
            value.toByte(), (value ushr 8).toByte(), 0, 0)
    }

    fun decode(bytes: ByteArray): Frame? {
        if (bytes.size != FRAME_SIZE || u8(bytes, 0) != VERSION) return null
        fun b(index: Int) = u8(bytes, index)
        fun u16(index: Int) = b(index) or (b(index + 1) shl 8)
        fun s16(index: Int) = u16(index).toShort().toInt()
        fun u32(index: Int) = u16(index).toLong() or (u16(index + 2).toLong() shl 16)
        fun angle(index: Int) = s16(index).takeUnless { it == Short.MIN_VALUE.toInt() }?.div(100.0)
        fun gravity(index: Int): Vec3? =
            Vec3(s16(index) / 16384.0, s16(index + 2) / 16384.0, s16(index + 4) / 16384.0)
                .takeIf { it.length in 0.98..1.02 }?.unit()
        val flag = b(3)
        val id = b(2)
        return when (b(1)) {
            1 -> Capabilities(b(2), b(3), b(4), b(5), b(6), b(7), b(8), b(9), b(10),
                b(11) and 1 != 0, b(12), b(13), b(14), "${b(15)}.${b(16)}.${b(17)}", b(18))
            2 -> if (id in 0 until SLOT_COUNT) {
                val state = State.entries.getOrNull(b(16)) ?: return null
                Tilt(id, u16(4), u32(6), flag and 1 != 0, flag and 2 != 0, flag and 4 != 0,
                    angle(10), angle(12), angle(14), state)
            } else null
            3 -> if (id in 0 until SLOT_COUNT) Raw(id, u16(4), List(6) { s16(6 + it * 2) }) else null
            4 -> if (id in 0 until SLOT_COUNT) Health(id, b(3), b(4),
                b(5).takeUnless { it == 255 }, b(6).takeUnless { it == 255 },
                b(7), u32(8), b(12) != 0) else null
            5 -> Result(b(2), b(3), b(4), b(5), b(6))
            6 -> Settings(u16(2), u16(4), u16(6), u16(8), u16(10), u16(12))
            7 -> if (b(3) in 0..3) Personal(b(2), b(3), List(4) { b(4 + it) }, u16(8), u16(10),
                b(12), b(13), b(14) != 0, b(15).takeIf { it in 0..3 }) else null
            8 -> if (id in 0 until SLOT_COUNT) Metrics(id, u16(4), angle(6), angle(8), angle(10),
                b(12).takeIf { it <= 100 }, b(13), b(14).takeIf { it < SLOT_COUNT }, b(15).takeIf { it < SLOT_COUNT }) else null
            9 -> Analog(List(4) { u16(4 + it * 2).takeUnless { n -> n == 65535 } },
                u16(12).takeUnless { it == 65535 }, b(14).takeIf { it <= 100 }, b(15) != 0)
            10 -> System(b(2), b(3) != 0, u32(4), u32(8), u32(12), u32(16))
            12 -> Activity(u16(2), u32(4), u32(8), u32(12), u32(16))
            11 -> if (id in 0 until SLOT_COUNT) Orientation(id, u16(4),
                if (flag and 1 != 0) gravity(6) ?: return null else null,
                if (flag and 2 != 0) gravity(12) ?: return null else null
            ) else null
            else -> null
        }
    }

    private fun u8(bytes: ByteArray, index: Int) = bytes[index].toInt() and 0xff
}

