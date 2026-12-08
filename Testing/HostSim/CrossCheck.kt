package org.posturewearable.app
import java.io.File
import org.posturewearable.app.domain.PostureGeometry
import org.posturewearable.app.domain.Vec3
fun main(args: Array<String>) {
    val f = File(args.single()).readLines().filter { it.isNotBlank() }.associate { l ->
        val (k, v) = l.split(' '); k to v.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
    fun near(a: Double?, b: Double, tol: Double = 1.0) = a != null && Math.abs(a - b) <= tol
    val m = Protocol.decode(f.getValue("manifest")) as Protocol.Capabilities
    println("manifest: supported=${m.supportedBuses} configured=${m.configuredBuses} ready=${m.readyBuses} slots cfg=${m.configured} det=${m.detected} samp=${m.sampling} cal=${m.calibrated} fault=${m.fault} storage=${m.storage} fw=${m.firmware}")
    check(m.configured == 15 && m.detected == 15 && m.sampling == 15 && m.calibrated == 15 && m.fault == 0 && m.storage && m.firmware == "1.1.1" && m.orientationStream)
    val profile = Protocol.decode(f.getValue("settings2")) as Protocol.Personal
    check(profile.active == 0 && profile.masks == listOf(15, 0, 0, 0) && profile.modelVersion == 1)
    val analog = Protocol.decode(f.getValue("analog")) as Protocol.Analog
    check(analog.flex.all { it == null } && analog.batteryMv == null && analog.batteryPercent == null)
    val t0 = Protocol.decode(f.getValue("tilt0")) as Protocol.Tilt
    val t1 = Protocol.decode(f.getValue("tilt1")) as Protocol.Tilt
    val t3 = Protocol.decode(f.getValue("tilt3")) as Protocol.Tilt
    println("tilt0 dev=${t0.deviation} state=${t0.state} | tilt1 dev=${t1.deviation} roll=${t1.roll} pitch=${t1.pitch} state=${t1.state} | tilt3 dev=${t3.deviation} roll=${t3.roll} state=${t3.state}")
    check(near(t0.deviation, 0.0, 0.5) && t0.state == Protocol.State.NEUTRAL && t0.calibrated)
    check(near(t1.deviation, 28.0) && t1.state == Protocol.State.ALERT)
    check(near(t3.deviation, 40.0) && t3.state == Protocol.State.ALERT)
    check(t1.roll!!.let { Math.abs(it) } > 27.0 && Math.abs(t3.roll!!) > 39.0 && t1.roll!! * t3.roll!! < 0)   // opposite lean directions give opposite signs
    check(t1.sequence == t0.sequence && t1.uptimeMs == t0.uptimeMs)
    val h2 = Protocol.decode(f.getValue("health2")) as Protocol.Health
    val h3 = Protocol.decode(f.getValue("health3")) as Protocol.Health
    println("health2 bus=${h2.bus} addr=0x${h2.address.toString(16)} ad0=${h2.ad0} sda=${h2.sda} scl=${h2.scl} | health3 bus=${h3.bus} addr=0x${h3.address.toString(16)} ad0=${h3.ad0}")
    check(h2.bus == 1 && h2.address == 0x68 && h2.ad0 == 0 && h2.sda == 25 && h2.scl == 26 && h3.address == 0x69 && h3.ad0 == 1 && h3.probed)
    val r1 = Protocol.decode(f.getValue("raw1")) as Protocol.Raw
    println("raw1 axes=${r1.axes}")
    check(Math.abs(r1.axes[1] / 16384.0 - Math.sin(Math.toRadians(28.0))) < 0.01 && Math.abs(r1.axes[2] / 16384.0 - Math.cos(Math.toRadians(28.0))) < 0.01)
    val s = Protocol.decode(f.getValue("settings")) as Protocol.Settings
    check(s.thresholdCdeg == 1500 && s.dwellMs == 2500 && s.sampleMs == 20 && s.streamMs == 200 && s.calibrationMs == 3000 && s.timeoutMs == 15000)
    val acc = Protocol.decode(f.getValue("accepted")) as Protocol.Result
    val fin = Protocol.decode(f.getValue("calfinal")) as Protocol.Result
    println("calibration: accepted=${acc.code} slots=${acc.slots} -> final=${fin.code} '${fin.message()}'")
    check(acc.code == Protocol.ACCEPTED && acc.token == 9 && acc.slots == 15 && fin.code == Protocol.OK && fin.slots == 15)
    fun orientation(key: String) = Protocol.decode(f.getValue(key)) as Protocol.Orientation
    val poses = (0 until 4).map { id ->
        val sample = orientation("orientation$id")
        check(sample.id == id && sample.sequence == t1.sequence && sample.neutral == Vec3.Z)
        checkNotNull(PostureGeometry.fromGravity(id, checkNotNull(sample.gravity), sample.neutral, Vec3.Z))
    }
    check(poses[1].up.y < 0.90 && poses[3].up.y < 0.80)
    for (count in 1..4) check(PostureGeometry.spine(poses.take(count)).size == count)
    check(orientation("singlepreview").gravity == Vec3.Z && orientation("singlepreview").neutral == null)
    check(orientation("singlemissing").gravity == null)
    val singleAccepted = Protocol.decode(f.getValue("singleaccepted")) as Protocol.Result
    val singleFinal = Protocol.decode(f.getValue("singlefinal")) as Protocol.Result
    check(singleAccepted == Protocol.Result(Protocol.TRAIN_NEUTRAL, 21, Protocol.ACCEPTED, 1))
    check(singleFinal == Protocol.Result(Protocol.TRAIN_NEUTRAL, 21, Protocol.OK, 1))
    check(orientation("singlecalibrated").neutral == Vec3.Z)
    val forward = checkNotNull(PostureGeometry.fromGravity(0, Vec3(0.0, 0.8, -0.6), Vec3.Y, Vec3.Y))
    val sideways = checkNotNull(PostureGeometry.fromGravity(1, Vec3(-0.6, 0.8, 0.0), Vec3.Y, Vec3.Y))
    check(near(forward.up.z, 0.6, 0.0001) && near(forward.up.x, 0.0, 0.0001))
    check(near(sideways.up.x, 0.6, 0.0001) && near(sideways.up.z, 0.0, 0.0001))
    val sparse = PostureGeometry.spine(listOf(poses[0], poses[3]))
    check(sparse.map { it.id } == listOf(3, 0) && sparse[0].end == sparse[1].start)
    println("Single-IMU Train Neutral accepted and saved; four orientation slots decoded into separate segments")
    println("END-TO-END FIRMWARE -> APP DECODER CROSS-CHECK PASSED")
}
