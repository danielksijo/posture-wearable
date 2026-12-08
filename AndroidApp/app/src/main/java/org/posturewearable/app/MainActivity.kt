package org.posturewearable.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModelProvider
import org.posturewearable.app.service.WearableService
import org.posturewearable.app.ui.WearableUi
import org.posturewearable.app.ui.WearableViewModel

class MainActivity : ComponentActivity() {
    private lateinit var model: WearableViewModel
    private var bound = false
    private var attemptedRestore = false
    private val serviceBinding = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            model.attach((binder as? WearableService.LocalBinder)?.service)
        }
        override fun onServiceDisconnected(name: ComponentName?) { model.attach(null) }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (scanPermissions().all { permission -> checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }) beginScan()
        else model.notice("Allow Nearby devices to connect the wearable")
    }
    private val turnOn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) beginScan()
    }
    private var exportJson = false
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) model.export(uri, exportJson)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = ViewModelProvider(this)[WearableViewModel::class.java]
        bound = bindService(Intent(this, WearableService::class.java), serviceBinding, Context.BIND_AUTO_CREATE)
        setContent {
            WearableUi(model, ::requestScan, { json ->
                exportJson = json
                export.launch(if (json) "posture-data.json" else "posture-data.csv")
            })
        }
    }

    override fun onStart() {
        super.onStart()
        if (!attemptedRestore) {
            attemptedRestore = true
            model.restoreIfRemembered { runCatching { WearableService.start(this, true) } }
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(serviceBinding)
        model.attach(null)
        super.onDestroy()
    }

    private fun scanPermissions(): List<String> = if (Build.VERSION.SDK_INT >= 31) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun requestScan() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            model.notice("Bluetooth LE is unavailable on this device")
            return
        }
        val requested = scanPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (requested.isNotEmpty()) {
            permissions.launch(requested.toTypedArray())
            return
        }
        beginScan()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun beginScan() {
        val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            model.notice("Bluetooth LE is unavailable on this device")
            return
        }
        if (!adapter.isEnabled) {
            turnOn.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        scanNow()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        scanNow()
    }

    private fun scanNow() {
        runCatching { WearableService.start(this); model.scan() }.onFailure {
            model.notice("Bluetooth monitoring could not start")
        }
    }
}
