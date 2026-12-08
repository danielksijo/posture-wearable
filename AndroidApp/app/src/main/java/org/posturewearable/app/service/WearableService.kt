package org.posturewearable.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.posturewearable.app.BleClient
import org.posturewearable.app.History
import org.posturewearable.app.MainActivity
import org.posturewearable.app.Protocol
import org.posturewearable.app.data.DeviceRepository
import org.posturewearable.app.data.DeviceState
import org.posturewearable.app.data.Event
import org.posturewearable.app.data.Minute
import org.posturewearable.app.data.Options
import org.posturewearable.app.data.Session
import org.posturewearable.app.data.SettingsStore
import org.posturewearable.app.data.WearableDatabase
import org.posturewearable.app.domain.Analytics

class WearableService : Service(), DeviceRepository {
    inner class LocalBinder : Binder() { val service get() = this@WearableService }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(DeviceState())
    override val state: StateFlow<DeviceState> get() = mutable
    private val settings by lazy { SettingsStore(this) }
    private val tracking by lazy { WearableDatabase.get(this).tracking() }
    private lateinit var ble: BleClient
    private var options = Options()
    private var foreground = false
    private var restored = false
    private var connected = false
    private var session: Session? = null
    private var openedAlert: Long? = null
    private var lastAt = 0L
    private var lastTilt: Protocol.Tilt? = null
    private var lastMinuteSent = -10_000_000L
    private val pending = linkedMapOf<Pair<Int, Long>, Minute>()
    private var saving = false
    private var paused = false
    private val lastSeen = LongArray(Protocol.SLOT_COUNT)
    private val orientationSeen = LongArray(Protocol.SLOT_COUNT)

    override fun onCreate() {
        super.onCreate()
        ble = BleClient(this, ::refreshLink, ::frame, ::log)
        ble.start()
        channels()
        scope.launch { settings.flow.collect { options = it } }
        scope.launch {
            runCatching { tracking.closeSessions(System.currentTimeMillis()) }
            importLegacyDays()
            prune()
            var lastMaintenance = 0L
            while (true) {
                delay(500)
                val now = SystemClock.elapsedRealtime()
                mutable.update { s ->
                    val active = s.angles.filterKeys { now - lastSeen[it] < 1600 }
                    val orientations = s.orientations.filterKeys { now - orientationSeen[it] < 1600 }
                    if (active.size == s.angles.size && orientations.size == s.orientations.size) s
                    else s.copy(angles = active, orientations = orientations,
                        metrics = s.metrics.filterKeys { it in active }, raw = s.raw.filterKeys { it in active })
                }
                ble.checkStream(now)
                if (now - lastMaintenance < 2000) continue
                lastMaintenance = now
                flush()
                if (foreground) {
                    ble.pollRssi()
                    notifyCurrent()
                }
                if (state.value.extended && now - lastMinuteSent >= 120_000 && ble.canSend) {
                    val at = LocalTime.now()
                    if (ble.syncClock(at.hour * 60 + at.minute)) lastMinuteSent = now
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            disconnect()
            return START_NOT_STICKY
        }
        if (!permitted(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!foreground) {
            try {
                startForeground(NOTIFICATION_ID, notification(state.value.status))
                foreground = true
            } catch (e: SecurityException) {
                log("Background monitoring is unavailable without Bluetooth permission")
                stopSelf()
                return START_NOT_STICKY
            } catch (e: IllegalStateException) {
                log("Open the app to resume background monitoring")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (intent?.action == RESTORE && !restored && !ble.hasConnection && !ble.scanning) {
            restored = true
            scope.launch {
                val known = settings.flow.first().address
                if (known.isNotEmpty() && restored && !ble.hasConnection && !ble.scanning) ble.restore(known)
            }
        }
        return START_NOT_STICKY
    }

    fun scan() {
        if (!permitted(this)) return
        restored = false
        ble.scan()
    }

    fun connect(candidate: BleClient.Candidate) {
        restored = false
        scope.launch { settings.remember(candidate.address) }
        ble.connect(candidate)
    }

    fun disconnect() {
        restored = false
        ble.disconnect()
        scope.launch { settings.remember(""); flush() }
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    fun togglePause(): Boolean {
        paused = !paused
        lastTilt = null
        openedAlert = null
        return paused
    }

    fun focusSession() {
        closeSession()
        val next = Session(System.currentTimeMillis(), device = state.value.label ?: "Focus")
        session = next
        scope.launch { tracking.save(next) }
        log("Focus session started")
    }

    override fun send(op: Int, value: Int) {
        if (op > Protocol.SET_DWELL && !state.value.extended) return
        ble.send(op, value)
        refreshLink()
    }

    override fun onDestroy() {
        closeSession()
        ble.dispose()
        val finalRows = pending.values.toList()
        if (finalRows.isNotEmpty()) background.launch { runCatching { tracking.record(finalRows) } }
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshLink() {
        val ready = ble.ready
        if (connected && !ready) {
            closeSession()
            lastTilt = null
            openedAlert = null
            mutable.update { DeviceState(events = it.events) }
        } else if (!connected && ready) {
            val opened = Session(System.currentTimeMillis(), device = ble.deviceLabel ?: "Posture Wearable")
            session = opened
            scope.launch { tracking.save(opened) }
            lastMinuteSent = -10_000_000L
        }
        connected = ready
        mutable.update { s -> s.copy(
            status = ble.status, ready = ready, candidates = ble.candidates, scanning = ble.scanning,
            rssi = ble.rssi, invalid = ble.invalidFrames, label = ble.deviceLabel, reply = ble.response,
            canSend = ble.canSend
        ) }
    }

    private fun frame(packet: Protocol.Frame) {
        val s = state.value
        val next = when (packet) {
            is Protocol.Capabilities -> {
                if (s.cap?.sampling != packet.sampling) {
                    lastTilt = null
                    openedAlert = null
                }
                s.copy(cap = packet, angles = s.angles.filterKeys { packet.slot(packet.sampling, it) },
                    orientations = s.orientations.filterKeys { packet.slot(packet.sampling, it) },
                    metrics = s.metrics.filterKeys { packet.slot(packet.sampling, it) })
            }
            is Protocol.Settings -> s.copy(settings = packet)
            is Protocol.Personal -> {
                if (packet.active != s.personal?.active) {
                    lastTilt = null
                    openedAlert = null
                }
                s.copy(personal = packet, metrics = s.metrics.filterValues { it.profile == packet.active })
            }
            is Protocol.Analog -> s.copy(analog = packet)
            is Protocol.System -> s.copy(system = packet)
            is Protocol.Health -> s.copy(health = s.health + (packet.id to packet))
            is Protocol.Activity -> s.copy(activity = packet)
            is Protocol.Raw -> s.copy(raw = s.raw + (packet.id to packet))
            is Protocol.Metrics -> s.copy(metrics = s.metrics + (packet.id to packet))
            is Protocol.Orientation -> {
                orientationSeen[packet.id] = SystemClock.elapsedRealtime()
                s.copy(orientations = s.orientations + (packet.id to packet))
            }
            is Protocol.Result -> {
                if (packet.code == Protocol.OK && packet.op in listOf(Protocol.CALIBRATE, Protocol.TRAIN_NEUTRAL, Protocol.TRAIN_BOW)) {
                    saveEvent("training", "Context ${packet.profile + 1}, sensor mask ${packet.slots}")
                }
                if (packet.code == Protocol.OK && packet.op == Protocol.FORGET) disconnect()
                state.value.copy(reply = ble.response, canSend = ble.canSend)
            }
            is Protocol.Tilt -> {
                val old = s.angles[packet.id]
                if (old?.sequence == packet.sequence) return
                val now = SystemClock.elapsedRealtime()
                lastSeen[packet.id] = now
                val mask = s.cap?.sampling ?: (1 shl packet.id)
                val reference = (0 until Protocol.SLOT_COUNT).firstOrNull { mask and (1 shl it) != 0 } == packet.id
                if (reference) record(packet, s, now)
                val period = (s.settings?.streamMs ?: 200).coerceAtLeast(1)
                val elapsed = old?.let { (packet.uptimeMs - it.uptimeMs) and 0xffffffffL } ?: 0
                val missing = if (elapsed > period * 1.6 && elapsed < 20_000) elapsed / period - 1 else 0
                s.copy(angles = s.angles + (packet.id to packet),
                    timeline = if (reference) (s.timeline + packet.state).takeLast(300) else s.timeline,
                    received = s.received + 1, estimatedGaps = s.estimatedGaps + missing)
            }
        }
        mutable.value = next.copy(canSend = ble.canSend)
    }

    private fun record(tilt: Protocol.Tilt, s: DeviceState, now: Long) {
        val last = lastTilt
        val recent = now - lastAt <= 1000
        lastAt = now
        lastTilt = tilt
        if (paused || last == null || !recent || !connected) return
        val data = Analytics.interval(last, tilt)
        if (data.tracked == 0L) return
        val wall = System.currentTimeMillis()
        val minute = wall / 60_000
        val key = tilt.id to minute
        val row = pending[key] ?: Minute(tilt.id, minute)
        val model = s.metrics[tilt.id]?.takeIf { it.sequence == last.sequence }
        pending[key] = row.copy(goodMs = row.goodMs + data.good, tiltMs = row.tiltMs + data.tilted,
            movingMs = row.movingMs + data.moving, alerts = row.alerts + data.alerts,
            flexSum = row.flexSum + (model?.flexion ?: 0.0),
            lateralSum = row.lateralSum + (model?.lateral ?: 0.0),
            measured = row.measured + if (model?.flexion != null) 1 else 0)
        if (data.alerts > 0) {
            openedAlert = wall
            saveEvent("alert", "IMU ${tilt.id + 1}")
            alertPhone(s.personal)
        }
        val alertedAt = openedAlert
        if (alertedAt != null && tilt.state == Protocol.State.NEUTRAL) {
            saveEvent("recovery", ((wall - alertedAt) / 1000).toString())
            openedAlert = null
        }
    }

    private fun closeSession() {
        val active = session ?: return
        session = null
        background.launch { runCatching { tracking.save(active.copy(ended = System.currentTimeMillis())) } }
    }

    private suspend fun flush() {
        if (saving || pending.isEmpty()) return
        val rows = pending.values.toList()
        pending.clear()
        saving = true
        try { tracking.record(rows) } catch (e: android.database.sqlite.SQLiteException) {
            log("History write failed")
        } finally { saving = false }
    }

    private fun saveEvent(type: String, value: String) {
        scope.launch { runCatching { tracking.event(Event(time = System.currentTimeMillis(), type = type, value = value)) } }
    }

    private fun log(text: String) {
        mutable.update { it.copy(events = (it.events + "${LocalTime.now().withNano(0)}  $text").takeLast(60)) }
    }

    private suspend fun prune() {
        val days = settings.flow.first().retention
        val wall = System.currentTimeMillis() - days * 86_400_000L
        runCatching {
            tracking.pruneMinutes(wall / 60_000)
            tracking.pruneEvents(wall)
            tracking.pruneSessions(wall)
        }
    }

    private suspend fun importLegacyDays(): Unit = withContext(Dispatchers.IO) {
        if (!getDatabasePath("posture-history.db").exists()) return@withContext
        runCatching {
            val oldDays = History(this@WearableService).use { it.recent(null) }
            for (day in oldDays) {
                val minute = LocalDate.parse(day.date).atStartOfDay(ZoneId.systemDefault()).toEpochSecond() / 60
                tracking.ensure(Minute(-1, minute, day.neutral, day.tilted, day.moving, day.alerts))
            }
        }
        Unit
    }

    private fun channels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(LIVE, "Connected wearable", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(ALERTS, "Posture alerts", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun notification(detail: String, channel: String = LIVE): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, WearableService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Posture Wearable")
            .setContentText(detail)
            .setContentIntent(open)
            .setOngoing(channel == LIVE)
            .setOnlyAlertOnce(channel == LIVE)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build()).build()
    }

    @SuppressLint("MissingPermission")
    private fun notifyCurrent() {
        if (notificationsAllowed()) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,
            notification(state.value.first?.state?.label ?: state.value.status))
    }

    @SuppressLint("MissingPermission")
    private fun alertPhone(personal: Protocol.Personal?) {
        val at = LocalTime.now()
        if (personal != null && (personal.feedback and 4 != 0 ||
                Analytics.quiet(at.hour * 60 + at.minute, personal.quietStart, personal.quietEnd))) return
        if (options.vibrate) getSystemService(Vibrator::class.java)?.vibrate(
            VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
        if (notificationsAllowed()) getSystemService(NotificationManager::class.java)
            .notify(17, notification("Sustained tilt. Return to your comfortable neutral pose.", ALERTS))
    }

    private fun notificationsAllowed() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val LIVE = "wearable_connection"
        private const val ALERTS = "posture_alerts"
        private const val NOTIFICATION_ID = 16
        private const val STOP = "org.posturewearable.STOP"
        const val RESTORE = "org.posturewearable.RESTORE"
        internal val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun permitted(context: Context) = Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        fun start(context: Context, restore: Boolean = false) {
            val intent = Intent(context, WearableService::class.java)
            if (restore) intent.action = RESTORE
            context.startForegroundService(intent)
        }
    }
}

class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !WearableService.permitted(context)) return
        val pending = goAsync()
        WearableService.background.launch {
            try {
                val options = SettingsStore(context).flow.first()
                if (options.onBoot && options.address.isNotEmpty()) WearableService.start(context, true)
            } catch (_: IllegalStateException) {
                // Device policy can defer restart until the user opens the app.
            } catch (_: SecurityException) {
                // A runtime grant may have changed since boot.
            } finally { pending.finish() }
        }
    }
}
