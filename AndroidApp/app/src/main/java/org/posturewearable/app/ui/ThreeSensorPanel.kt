package org.posturewearable.app.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.posturewearable.app.data.DeviceState

@Composable
internal fun placementSettings(): List<Int> {
    val prefs = LocalContext.current.getSharedPreferences("placement_mm", 0)
    var values by remember { mutableStateOf(listOf(0,150,250).mapIndexed { i,v -> prefs.getInt("s$i",v) }) }
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = !show }) { Text("Sensor distances from neck midpoint") }
    if (show) {
        listOf("Neck","Middle","Lower").forEachIndexed { i,label ->
            val min = if (i==0) 0 else values[i-1]+1
            val max = if (i==2) 900 else values[i+1]-1
            NumberField("$label · mm down the back",values[i],min..max,true) { v ->
                values = values.toMutableList().also { it[i]=v }
                prefs.edit().putInt("s$i",v).apply()
            }
        }
    }
    return values
}

@Composable
internal fun ActivityPanel(device: DeviceState, model: WearableViewModel) {
    val a=device.activity ?: return
    Text("Activity since power-on",style=MaterialTheme.typography.titleMedium)
    Text("Estimated steps ${a.steps}   ·   Active ${a.activeSeconds / 60}m ${a.activeSeconds % 60}s")
    Text("Bend-and-return events ${a.bends}   ·   Fast-cadence bouts ${a.runs}")
    var show by remember { mutableStateOf(false) }
    TextButton(onClick={show=!show}) { Text("Posture detection mix") }
    if (show) {
        for ((label,value) in listOf("Balanced" to 0x352,"Upper-back emphasis" to 0x732,"Personal bow emphasis" to 0x237)) {
            OutlinedButton(onClick={model.send(16,value)},enabled=device.canSend) { Text(label) }
        }
        listOf("Neck to middle","Middle to lower","Personal bow").forEachIndexed { i,label ->
            val shift=(2-i)*4
            val current=(a.weights shr shift) and 15
            val others=a.weights and (15 shl shift).inv()
            NumberField("$label weight",current,(if(others==0) 1 else 0)..15,device.canSend) { v -> model.send(16,others or (v shl shift)) }
        }
        Text("Capture neutral and a forward bend with all three sensors secured. Set angle and alert delay in Settings.")
    }
}
