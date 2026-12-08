package org.posturewearable.app

import java.io.File

fun main(args: Array<String>) {
    val fixtures = File(args.single()).readLines().filter { it.isNotBlank() }.associate { line ->
        val (label, content) = line.split(' ')
        label to content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
    fun read(label: String) = Protocol.decode(fixtures.getValue(label))
    val manifest = read("manifest") as Protocol.Capabilities
    check(manifest.supportedBuses == 3 && manifest.readyBuses == 3 && manifest.configured == 15)
    check(manifest.sampling == 5 && manifest.calibrated == 1 && manifest.storage)
    check(manifest.optionalOperational == 0 && manifest.firmware == "1.0.0")
    val tilt = read("tilt") as Protocol.Tilt
    check(tilt.id == 2 && tilt.sequence == 65520 && tilt.uptimeMs == 0x12345678L)
    check(tilt.roll == -20.0 && tilt.pitch == 10.0 && tilt.deviation == 20.0)
    check(tilt.state == Protocol.State.ALERT && tilt.calibrated && !tilt.moving)
    val absent = read("absent") as Protocol.Tilt
    check(absent.roll == null && absent.pitch == null && absent.deviation == null)
    val raw = read("raw") as Protocol.Raw
    check(raw.axes == listOf(-32768, 0, 16384, 127, -2, 2))
    val health = read("health") as Protocol.Health
    check(health.id == 3 && health.bus == 1 && health.sda == 17 && health.scl == 18)
    check(health.address == 0x69 && health.ad0 == 1 && health.errors == 0x01020304L && health.probed)
    val result = read("result") as Protocol.Result
    check(result.op == Protocol.CALIBRATE && result.token == 42 && result.code == Protocol.ACCEPTED && result.slots == 5)
    check(read("settings") == Protocol.Settings(1500, 2500, 20, 200, 3000, 15000))
    check(Protocol.command(Protocol.SET_THRESHOLD, 42, 2050).contentEquals(fixtures.getValue("threshold")))
    val bad = fixtures.getValue("tilt").copyOf()
    bad[0] = 2
    check(Protocol.decode(bad) == null)
    check(Protocol.decode(fixtures.getValue("tilt").copyOf(10)) == null)
    check(Demo.frame(0, 11_000).state == Protocol.State.ALERT)
    check(Demo.frame(0, 6900).moving)
    println("Protocol fixtures and simulation passed")
}

