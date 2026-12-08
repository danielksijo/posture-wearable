package org.posturewearable.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import org.posturewearable.app.domain.RetryPolicy

// All state changes run on the main looper, including copies of platform callbacks.
@SuppressLint("MissingPermission")
class BleClient(
    private val context: Context,
    private val onChange: () -> Unit,
    private val onFrame: (Protocol.Frame) -> Unit,
    private val onEvent: (String) -> Unit
) {
    data class Candidate(val device: BluetoothDevice, val address: String, val name: String, val rssi: Int)
    private enum class Phase { IDLE, CONNECTING, DISCOVERING, READING, BONDING, SUBSCRIBING, LISTENING, READY }
    private data class Request(val op: Int, val token: Int)
    private data class Command(val op: Int, val value: Int)
    private val handler = Handler(Looper.getMainLooper())
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val found = linkedMapOf<String, Candidate>()
    val candidates get() = found.values.toList()
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var phase = Phase.IDLE
    private var target: Candidate? = null
    private var control: BluetoothGattCharacteristic? = null
    private var pending: Request? = null
    private var queued: Command? = null
    private var token = 0
    private var retries = 0
    private var readyOnce = false
    private var writing = false
    private var quietWrite = false
    private var rssiBusy = false
    private var lastRssiAt = -5000L
    private var securityRetries = 0
    private var retriedStream = false
    private var lastNotification = 0L
    var status = "Disconnected"
        private set
    var response = ""
        private set
    var rssi: Int? = null
        private set
    var invalidFrames = 0
        private set
    val ready get() = phase == Phase.READY
    val hasConnection get() = phase != Phase.IDLE
    val canSend get() = ready && pending == null && queued == null
    val scanning get() = scanCallback != null
    val deviceLabel get() = target?.let { "${it.name} · ${it.address}" }
    private var registered = false
    private val bonds = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            val active = gatt ?: return
            if (phase != Phase.BONDING || device?.address != target?.address) return
            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                BluetoothDevice.BOND_BONDED -> subscribe(active)
                BluetoothDevice.BOND_NONE -> fail("Pairing ended. Check the wearable pairing window.", true)
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(bonds, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(bonds, filter)
        registered = true
    }

    fun dispose() {
        disconnect()
        if (registered) context.unregisterReceiver(bonds)
        registered = false
    }

    fun restore(address: String) {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return
        val remote = adapter?.getRemoteDevice(address) ?: return
        connect(Candidate(remote, address, "Posture Wearable", 0))
    }

    private val scanDeadline = Runnable {
        stopScan()
        update(if (found.isEmpty()) "No wearable found. Check power and tap Scan." else "Choose a wearable")
    }
    private val phaseDeadline = Runnable { fail("Bluetooth connection timed out", true) }
    private val commandDeadline = Runnable {
        pending = null
        response = "No reply received. Check the wearable status before retrying."
        onEvent(response)
        onChange()
    }
    private val attDeadline = Runnable { fail("Bluetooth operation stalled", true) }
    private val reconnect = Runnable { target?.let { connectNow(it) } }

    fun bluetoothAvailable() = adapter != null
    fun bluetoothEnabled() = adapter?.isEnabled == true

    fun scan() {
        disconnect()
        try {
            val active = adapter?.bluetoothLeScanner
            if (active == null) {
                update("Turn on Bluetooth to scan")
                return
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post {
                        if (scanCallback !== this) return@post
                        val address = result.device.address
                        val name = result.scanRecord?.deviceName ?: "Posture Wearable"
                        found[address] = Candidate(result.device, address, name, result.rssi)
                        onChange()
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (scanCallback !== this) return@post
                        stopScan()
                        update("BLE scan failed (code $errorCode)")
                    }
                }
            }
            scanner = active
            scanCallback = callback
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE)).build()
            active.startScan(listOf(filter), ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            handler.postDelayed(scanDeadline, 10_000)
            update("Scanning for wearables…")
        } catch (e: SecurityException) {
            stopScan()
            update("Bluetooth scan permission is unavailable")
        } catch (e: IllegalStateException) {
            stopScan()
            update("Bluetooth is unavailable")
        }
    }

    fun connect(candidate: Candidate) {
        stopScan()
        closeGatt()
        handler.removeCallbacks(reconnect)
        found.clear()
        target = candidate
        retries = 0
        readyOnce = false
        invalidFrames = 0
        connectNow(candidate)
    }

    private fun connectNow(candidate: Candidate) {
        try {
            phase = Phase.CONNECTING
            val auto = readyOnce && retries >= 2
            gatt = candidate.device.connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                fail("Could not open Bluetooth connection", true)
                return
            }
            handler.postDelayed(phaseDeadline, if (auto) 30_000 else 14_000)
            update("Connecting to ${candidate.name}…")
        } catch (e: SecurityException) {
            fail("Bluetooth connection permission is unavailable", false)
        } catch (e: IllegalStateException) {
            fail("Bluetooth is unavailable", false)
        }
    }

    fun disconnect() {
        handler.removeCallbacks(reconnect)
        stopScan()
        closeGatt()
        found.clear()
        target = null
        readyOnce = false
        retries = 0
        response = ""
        update("Disconnected")
    }

    fun send(op: Int, value: Int = 0) {
        if (!canSend) return
        if (writing || rssiBusy) {
            queued = Command(op, value)
            response = "Waiting for Bluetooth…"
            onChange()
        } else {
            write(op, value)
        }
    }

    fun syncClock(minutes: Int): Boolean {
        if (!canSend || writing || rssiBusy) return false
        write(Protocol.SET_TIME, minutes, quiet = true)
        return writing
    }

    private fun sendQueued() {
        val command = queued ?: return
        if (!ready || writing || rssiBusy) return
        queued = null
        write(command.op, command.value)
    }

    private fun write(op: Int, value: Int, quiet: Boolean = false) {
        val active = gatt ?: return
        val characteristic = control ?: return
        token = token % 255 + 1
        val bytes = Protocol.command(op, token, value)
        if (!quiet) pending = Request(op, token)
        writing = true
        quietWrite = quiet
        val capture = op in listOf(Protocol.CALIBRATE, Protocol.TRAIN_NEUTRAL, Protocol.TRAIN_BOW)
        if (!quiet) response = if (capture) "Requesting calibration…" else "Waiting for wearable…"
        val started = attempt {
            if (Build.VERSION.SDK_INT >= 33) {
                active.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                characteristic.value = bytes
                active.writeCharacteristic(characteristic)
            }
        }
        if (!started) {
            pending = null
            writing = false
            if (!quiet) {
                response = "Bluetooth command could not start"
                onEvent(response)
            }
        } else {
            handler.postDelayed(attDeadline, 5000)
            if (!quiet) handler.postDelayed(commandDeadline, if (capture) 18_000 else 6000)
        }
        onChange()
    }

    fun pollRssi() {
        val now = SystemClock.elapsedRealtime()
        if (!canSend || writing || rssiBusy || now - lastRssiAt < 5000) return
        val active = gatt ?: return
        lastRssiAt = now
        rssiBusy = attempt { active.readRemoteRssi() }
        if (rssiBusy) {
            handler.postDelayed(attDeadline, 5000)
            onChange()
        }
    }

    fun checkStream(now: Long) {
        val active = gatt ?: return
        if ((phase != Phase.LISTENING && !ready) || now - lastNotification < 6000 ||
            writing || rssiBusy || pending != null) return
        if (!retriedStream) {
            retriedStream = true
            subscribe(active)
        } else {
            fail("Connected but no wearable data arrived. Check the firmware version and BLE bond", false)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (gatt !== connection) return@post
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("Bluetooth disconnected (code $status)", true)
                } else if (newState == BluetoothProfile.STATE_CONNECTED && phase == Phase.CONNECTING) {
                    phase = Phase.DISCOVERING
                    update("Looking up BLE service…")
                    if (!attempt { connection.discoverServices() }) fail("Could not start service discovery", true)
                }
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, status: Int) {
            handler.post {
                if (gatt !== connection || phase != Phase.DISCOVERING) return@post
                val service = connection.getService(Protocol.SERVICE)
                val manifest = service?.getCharacteristic(Protocol.MANIFEST)
                val stream = service?.getCharacteristic(Protocol.STREAM)
                control = service?.getCharacteristic(Protocol.CONTROL)
                if (status != BluetoothGatt.GATT_SUCCESS || manifest == null ||
                    stream?.getDescriptor(Protocol.CCCD) == null || control == null) {
                    fail("Wearable BLE service is incomplete", false)
                    return@post
                }
                phase = Phase.READING
                if (!attempt { connection.readCharacteristic(manifest) }) fail("Could not read capabilities", true)
            }
        }

        override fun onCharacteristicRead(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                          value: ByteArray, status: Int) {
            handleRead(connection, characteristic, value.copyOf(), status)
        }

        @Deprecated("Used on Android 12 and earlier")
        override fun onCharacteristicRead(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                          status: Int) {
            if (Build.VERSION.SDK_INT < 33) {
                handleRead(connection, characteristic, characteristic.value?.copyOf() ?: byteArrayOf(), status)
            }
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            handler.post {
                if (gatt !== connection || phase != Phase.SUBSCRIBING || descriptor.uuid != Protocol.CCCD) return@post
                if ((status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
                        status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) && securityRetries < 2) {
                    ++securityRetries
                    handler.postDelayed({ if (gatt === connection && phase == Phase.SUBSCRIBING) subscribe(connection) }, 500)
                    return@post
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("Could not subscribe to posture data (code $status)", true)
                    return@post
                }
                phase = Phase.LISTENING
                lastNotification = SystemClock.elapsedRealtime()
                handler.removeCallbacks(phaseDeadline)
                update("Bluetooth subscribed. Waiting for wearable data…")
                write(Protocol.QUERY, 0, quiet = true)
            }
        }

        override fun onCharacteristicWrite(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                           status: Int) {
            handler.post {
                if (gatt !== connection || characteristic.uuid != Protocol.CONTROL || !writing) return@post
                writing = false
                handler.removeCallbacks(attDeadline)
                if (status != BluetoothGatt.GATT_SUCCESS && !quietWrite) {
                    pending = null
                    handler.removeCallbacks(commandDeadline)
                    response = "Bluetooth write failed (code $status)"
                    onEvent(response)
                }
                sendQueued()
                onChange()
            }
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                             value: ByteArray) {
            handleNotification(connection, characteristic, value.copyOf())
        }

        @Deprecated("Used on Android 12 and earlier")
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                handleNotification(connection, characteristic, characteristic.value?.copyOf() ?: byteArrayOf())
            }
        }

        override fun onReadRemoteRssi(connection: BluetoothGatt, value: Int, status: Int) {
            handler.post {
                if (gatt !== connection || !rssiBusy) return@post
                handler.removeCallbacks(attDeadline)
                rssiBusy = false
                rssi = value.takeIf { status == BluetoothGatt.GATT_SUCCESS }
                sendQueued()
                onChange()
            }
        }
    }

    private fun handleRead(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                           bytes: ByteArray, status: Int) {
        handler.post {
            if (gatt !== connection || phase != Phase.READING || characteristic.uuid != Protocol.MANIFEST) return@post
            val capabilities = Protocol.decode(bytes) as? Protocol.Capabilities
            if (status != BluetoothGatt.GATT_SUCCESS || capabilities == null) {
                fail("Could not read a protocol v${Protocol.VERSION} capability manifest", false)
                return@post
            }
            onFrame(capabilities)
            if (capabilities.extended && connection.device.bondState != BluetoothDevice.BOND_BONDED) {
                phase = Phase.BONDING
                handler.removeCallbacks(phaseDeadline)
                handler.postDelayed(phaseDeadline, 40_000)
                update("Pair with the wearable in the Android prompt")
                if (!attempt { connection.device.bondState == BluetoothDevice.BOND_BONDING || connection.device.createBond() }) {
                    fail("Could not start Bluetooth pairing", true)
                }
                return@post
            }
            subscribe(connection)
        }
    }

    private fun subscribe(connection: BluetoothGatt) {
            handler.removeCallbacks(phaseDeadline)
            handler.postDelayed(phaseDeadline, 14_000)
            val stream = connection.getService(Protocol.SERVICE).getCharacteristic(Protocol.STREAM)
            val cccd = stream.getDescriptor(Protocol.CCCD)
            phase = Phase.SUBSCRIBING
        update("Enabling wearable data…")
            val started = attempt {
                if (!connection.setCharacteristicNotification(stream, true)) return@attempt false
                val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) {
                    connection.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
                } else {
                    cccd.value = enable
                    connection.writeDescriptor(cccd)
                }
            }
            if (!started) fail("Could not start the notification subscription", true)
    }

    private fun handleNotification(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic,
                                   bytes: ByteArray) {
        handler.post {
            if (gatt !== connection || (phase != Phase.LISTENING && !ready) ||
                characteristic.uuid != Protocol.STREAM) return@post
            val frame = Protocol.decode(bytes)
            if (frame == null) {
                ++invalidFrames
                onChange()
                return@post
            }
            lastNotification = SystemClock.elapsedRealtime()
            if (phase == Phase.LISTENING) {
                phase = Phase.READY
                readyOnce = true
                retries = 0
                retriedStream = false
                update("Receiving wearable data")
            }
            if (frame is Protocol.Result) {
                val request = pending
                if (request?.token == frame.token && request.op == frame.op) {
                    response = frame.message()
                    if (frame.code != Protocol.ACCEPTED) {
                        pending = null
                        handler.removeCallbacks(commandDeadline)
                    }
                }
                onEvent("Command ${frame.op} #${frame.token} · ${frame.message()}")
            }
            onFrame(frame)
        }
    }

    private fun stopScan() {
        val callback = scanCallback
        scanCallback = null
        handler.removeCallbacks(scanDeadline)
        if (callback != null) attempt { scanner?.stopScan(callback); true }
        scanner = null
    }

    private fun closeGatt() {
        val active = gatt
        gatt = null
        phase = Phase.IDLE
        control = null
        pending = null
        queued = null
        writing = false
        rssiBusy = false
        securityRetries = 0
        retriedStream = false
        rssi = null
        lastRssiAt = -5000L
        handler.removeCallbacks(phaseDeadline)
        handler.removeCallbacks(attDeadline)
        handler.removeCallbacks(commandDeadline)
        if (active != null) {
            attempt { active.disconnect(); true }
            attempt { active.close(); true }
        }
    }

    private fun fail(message: String, retry: Boolean) {
        closeGatt()
        response = ""
        if (retry && target != null) {
            val delay = RetryPolicy.delay(retries, kotlin.random.Random.nextLong(0, 401))
            retries = (retries + 1).coerceAtMost(6)
            update("$message. Retrying…")
            handler.postDelayed(reconnect, delay)
        } else {
            update(message)
        }
    }

    private fun update(message: String) {
        status = message
        onEvent(message)
        onChange()
    }

    private inline fun attempt(action: () -> Boolean): Boolean = try {
        action()
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
}

