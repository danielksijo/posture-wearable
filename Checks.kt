import org.posturewearable.app.Protocol
import org.posturewearable.app.domain.*
import kotlin.math.*
fun main() {
    val neutral=Vec3.Z
    for (deg in listOf(-35,0,15,60)) {
        val r=Math.toRadians(deg.toDouble())
        val data=PostureGeometry.fromGravity(0,Vec3(0.0,sin(r),cos(r)), neutral, neutral)!!
        val expected=PostureGeometry.fromAngles(0,deg.toDouble(),0.0,true)
        check((data.up-expected.up).length<1e-8)
    }
    val bytes=ByteArray(20)
    bytes[0]=1; bytes[1]=12; bytes[2]=0x52; bytes[3]=3
    bytes[4]=200.toByte(); bytes[8]=45; bytes[12]=7; bytes[16]=2
    check(Protocol.decode(bytes)==Protocol.Activity(0x352,200,45,7,2))
    check(Protocol.command(16,1,0x352).contentEquals(byteArrayOf(1,16,1,0,0x52,3,0,0)))
    check(Protocol.decode(bytes.copyOf(18))==null)
    println("Calibrated gravity, signed forward bend, activity counters and weight command passed.")
}
