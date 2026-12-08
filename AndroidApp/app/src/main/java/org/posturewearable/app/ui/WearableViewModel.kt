package org.posturewearable.app.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.posturewearable.app.BleClient
import org.posturewearable.app.Protocol
import org.posturewearable.app.data.DemoRepository
import org.posturewearable.app.data.DeviceState
import org.posturewearable.app.data.Options
import org.posturewearable.app.data.SettingsStore
import org.posturewearable.app.data.WearableDatabase
import org.posturewearable.app.service.WearableService

class WearableViewModel(private val app: Application) : AndroidViewModel(app) {
    private val database = WearableDatabase.get(app)
    private val tracking = database.tracking()
    private val preferences = SettingsStore(app)
    val options = preferences.flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Options())
    val minutes = tracking.observe(0).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val events = tracking.events().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sessions = tracking.sessions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val live = MutableStateFlow(DeviceState())
    val message = MutableStateFlow("")
    val pause = MutableStateFlow(false)
    private var service: WearableService? = null
    private var collectReal: Job? = null
    private var runDemo: Job? = null
    private val demo = DemoRepository()
    private var scenario = 0
    val developer = MutableStateFlow(false)
    private var versionTaps = 0

    fun attach(active: WearableService?) {
        collectReal?.cancel()
        service = active
        if (active != null) collectReal = viewModelScope.launch {
            active.state.collect { if (runDemo == null) live.value = it }
        }
    }

    fun restoreIfRemembered(action: () -> Unit) = viewModelScope.launch {
        if (WearableService.permitted(app) && preferences.flow.first().address.isNotEmpty()) action()
    }

    fun scan() { simulation(false); service?.scan() }
    fun connect(candidate: BleClient.Candidate) { service?.connect(candidate) }
    fun disconnect() { service?.disconnect() }
    fun send(op: Int, value: Int = 0) { if (runDemo == null) service?.send(op, value) }
    fun focus() { if (runDemo == null && live.value.ready) service?.focusSession() }
    fun pause() { if (runDemo == null && live.value.ready) pause.value = service?.togglePause() ?: false }

    fun notice(value: String) { message.value = value }
    fun goal(n: Int) = viewModelScope.launch { preferences.goal(n) }
    fun theme(n: Int) = viewModelScope.launch { preferences.theme(n) }
    fun phone(enabled: Boolean) = viewModelScope.launch { preferences.vibrate(enabled) }
    fun onBoot(enabled: Boolean) = viewModelScope.launch { preferences.onBoot(enabled) }
    fun retention(n: Int) = viewModelScope.launch { preferences.retention(n) }

    fun scenario(n: Int) { scenario = n }
    fun simulation(enabled: Boolean) {
        if (enabled && runDemo == null) {
            val from = SystemClock.elapsedRealtime()
            runDemo = viewModelScope.launch {
                while (true) {
                    demo.step(SystemClock.elapsedRealtime() - from, scenario)
                    live.value = demo.state.value
                    delay(200)
                }
            }
        }
        if (!enabled && runDemo != null) {
            runDemo?.cancel()
            runDemo = null
            live.value = service?.state?.value ?: DeviceState()
        }
    }

    fun tapVersion() {
        if (++versionTaps == 7) { developer.value = true; notice("Developer tools unlocked") }
    }

    fun export(uri: Uri, json: Boolean) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val outcome = runCatching {
            val rows = tracking.all()
            val bytes = if (json) JSONArray().apply {
                rows.forEach { row -> put(JSONObject().put("slot", row.slot + 1).put("minute", row.minuteEpoch)
                    .put("goodMs", row.goodMs).put("tiltMs", row.tiltMs).put("movingMs", row.movingMs)
                    .put("alerts", row.alerts).put("meanFlexion", row.measured.takeIf { it > 0 }?.let { row.flexSum / it } ?: JSONObject.NULL)
                    .put("meanLateral", row.measured.takeIf { it > 0 }?.let { row.lateralSum / it } ?: JSONObject.NULL)) }
            }.toString(2) else buildString {
                appendLine("slot,epochMinute,goodMs,tiltMs,movingMs,alerts,meanFlexion,meanLateral")
                rows.forEach {
                    appendLine("${it.slot + 1},${it.minuteEpoch},${it.goodMs},${it.tiltMs},${it.movingMs},${it.alerts}," +
                        "${it.flexSum.takeIf { _ -> it.measured > 0 }?.div(it.measured) ?: ""}," +
                        "${it.lateralSum.takeIf { _ -> it.measured > 0 }?.div(it.measured) ?: ""}")
                }
            }
            val stream = app.contentResolver.openOutputStream(uri) ?: error("File unavailable")
            stream.bufferedWriter().use { it.write(bytes) }
        }
        notice(if (outcome.isSuccess) "History saved" else "History export failed")
    }

    fun exportDiagnostics(uri: Uri) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val snapshot = live.value
        val result = runCatching {
            val stream = app.contentResolver.openOutputStream(uri) ?: error("File unavailable")
            stream.bufferedWriter().use { out ->
                out.appendLine(if (snapshot.simulation) "SIMULATION" else "Device diagnostics")
                out.appendLine(snapshot.copy(candidates = emptyList()).toString())
            }
        }
        notice(if (result.isSuccess) "Diagnostics saved" else "Diagnostics export failed")
    }
}
