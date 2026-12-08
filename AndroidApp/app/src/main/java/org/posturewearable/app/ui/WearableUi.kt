package org.posturewearable.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.delay
import org.posturewearable.app.Protocol
import org.posturewearable.app.data.DeviceState
import org.posturewearable.app.domain.Analytics
import org.posturewearable.app.domain.Totals
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private val gradient = listOf(Color(0xFF22D3EE), Color(0xFF6366F1), Color(0xFFA855F7))
private val night = darkColorScheme(primary = Color(0xFF87DDF2), secondary = Color(0xFFD4C1FF),
    background = Color(0xFF070B14), surface = Color(0xFF0F1626), surfaceVariant = Color(0xFF151E33),
    onBackground = Color(0xFFE6ECFF), onSurface = Color(0xFFE6ECFF), onSurfaceVariant = Color(0xFF9AA7C7),
    outlineVariant = Color(0xFF26324D))
private val day = lightColorScheme(primary = Color(0xFF333F9B), secondary = Color(0xFF67429C),
    background = Color(0xFFF3F5FF), surface = Color.White, surfaceVariant = Color(0xFFE9EDFB),
    onBackground = Color(0xFF18213A), onSurface = Color(0xFF18213A), onSurfaceVariant = Color(0xFF455276),
    outlineVariant = Color(0xFFBAC5DE))
private val profiles = listOf("Sitting", "Standing", "Custom A", "Custom B")
private const val appName = "Posture Wearable"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WearableUi(model: WearableViewModel, scan: () -> Unit, export: (Boolean) -> Unit) {
    val options by model.options.collectAsStateWithLifecycle()
    val device by model.live.collectAsStateWithLifecycle()
    val rows by model.minutes.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val sessions by model.sessions.collectAsStateWithLifecycle()
    val paused by model.pause.collectAsStateWithLifecycle()
    val notice by model.message.collectAsStateWithLifecycle()
    val unlocked by model.developer.collectAsStateWithLifecycle()
    val dark = options.theme == 1 || (options.theme == 0 && isSystemInDarkTheme())
    val navigator = rememberNavController()
    val back by navigator.currentBackStackEntryAsState()
    val route = back?.destination?.route ?: "Home"
    val messages = remember { SnackbarHostState() }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val days = remember(rows, zone) { rows.groupBy { Instant.ofEpochSecond(it.minuteEpoch * 60).atZone(zone).toLocalDate() } }
    val daily = if (device.simulation) emptyList() else days[today].orEmpty()
    val total = daily.fold(Totals()) { a, b -> a + b.totals() }
    val recordedEvents = if (device.simulation) emptyList() else events
    val diagnosticFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        it?.let(model::exportDiagnostics)
    }
    fun go(next: String) {
        if (next != route) navigator.navigate(next) { popUpTo("Home") { saveState = true }; launchSingleTop = true; restoreState = true }
    }
    LaunchedEffect(notice) {
        if (notice.isNotEmpty()) { messages.showSnackbar(notice); model.notice("") }
    }
    MaterialTheme(colorScheme = if (dark) night else day) {
        Scaffold(topBar = { TopAppBar(title = {
            Column {
                Text(appName, fontWeight = FontWeight.Bold)
                if (device.simulation) Text("SIMULATION · synthetic data", style = MaterialTheme.typography.labelMedium)
            }
        }, actions = { TextButton(onClick = { go("Device") }) { Text(if (device.ready) "Device" else "Connect") } }) },
            snackbarHost = { SnackbarHost(messages) }, bottomBar = {
                NavigationBar {
                    listOf("Home" to "◉", "Live" to "⌁", "3D" to "◇", "Train" to "⊙", "Insights" to "▥", "More" to "⋯")
                        .forEach { (label, symbol) ->
                            NavigationBarItem(selected = route == label, onClick = { go(label) },
                                icon = { Text(symbol) }, label = { Text(label) })
                        }
                }
            }) { inset ->
            NavHost(navigator, "Home", Modifier.padding(inset)) {
                composable("Home") { Page("Home", device.status) {
                    Panel("Live posture") {
                        val current = device.first
                        Dial(current?.deviation ?: 0.0, degrees(current?.deviation), current?.state?.label ?: "Awaiting live data")
                        Text("${device.angles.size} live sensors · ${profiles.getOrNull(device.personal?.active ?: -1) ?: "Context unset"}")
                        Text("Battery ${device.analog?.batteryPercent?.let { "$it%" } ?: "unavailable"}")
                    }
                    Panel("Today") {
                        Text(total.score?.let { "$it% posture score" } ?: "No calibrated still time yet")
                        Text("${duration(total.good)} acceptable posture of ${options.goal} min goal")
                        LinearProgressIndicator(progress = { (total.good / (options.goal * 60_000f)).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth())
                        Button(onClick = { go("Train") }) { Text("Train posture") }
                        OutlinedButton(onClick = model::pause, enabled = device.ready && !device.simulation) {
                            Text(if (paused) "Resume recording" else "Pause recording") }
                        OutlinedButton(onClick = model::focus, enabled = device.ready && !device.simulation) { Text("Start focus session") }
                    }
                    Panel("Recent alerts") {
                        val alerts = recordedEvents.filter { it.type == "alert" }.take(3)
                        if (alerts.isEmpty()) Text("No recorded alerts")
                        alerts.forEach { Text("${stamp(it.time)} · ${it.value}") }
                    }
                } }
                composable("Live") { Page("Live", "Orientation and sensor health") {
                    Panel("Back line") { Spine(device) }
                    if (device.timeline.isNotEmpty()) Panel("Recent posture states") {
                        Canvas(Modifier.fillMaxWidth().height(12.dp).semantics { contentDescription = "State timeline" }) {
                            val width = size.width / device.timeline.size
                            device.timeline.forEachIndexed { i, state ->
                                drawRect(stateColor(state), Offset(i * width, 0f), Size(width, size.height))
                            }
                        }
                        Text("Acceptable · Pending · Sustained · Moving")
                    }
                    repeat(3) { id -> Panel("IMU ${id + 1}") {
                        val tilt = device.angles[id]
                        val flex = aligned(device, id)
                        Text(tilt?.state?.label ?: sensorStatus(device, id))
                        if (tilt != null) Text(if (flex?.flexion != null)
                            "Flexion ${degrees(flex.flexion)} · Lateral ${degrees(flex.lateral)}"
                        else "Local X ${degrees(tilt.roll)} · Local Y ${degrees(tilt.pitch)}")
                        flex?.similarity?.let { Text("Forward template similarity $it%") }
                    } }
                } }
                composable("3D") { Page("3D posture") {
                    ActivityPanel(device, model)
                    PostureDemo(device, openDevice = { go("Device") }, openTraining = { go("Train") })
                } }
                composable("Train") { Page("Train", "Use a comfortable pose you can repeat") { Training(device, model) } }
                composable("Insights") { Page("Insights", if (device.simulation) "Simulation is excluded from history" else "Recorded on this phone") {
                    var period by remember { mutableIntStateOf(1) }
                    val n = listOf(1, 7, 30)[period]
                    val dates = (n - 1 downTo 0).map { today.minusDays(it.toLong()) }
                    val points = dates.map { time ->
                        if (device.simulation) Totals() else days[time].orEmpty().fold(Totals()) { a, b -> a + b.totals() }
                    }
                    val sum = points.fold(Totals(), Totals::plus)
                    val prior = if (device.simulation) Totals() else (n until 2 * n).fold(Totals()) { a, i ->
                        days[today.minusDays(i.toLong())].orEmpty().fold(a) { b, row -> b + row.totals() }
                    }
                    TabRow(selectedTabIndex = period) {
                        listOf("Day", "Week", "Month").forEachIndexed { i, label ->
                            Tab(period == i, { period = i }, text = { Text(label) })
                        }
                    }
                    Panel(sum.score?.let { "$it% posture score" } ?: "No calibrated still time") {
                        Text("Acceptable ${duration(sum.good)} · Tilted ${duration(sum.tilted)} · Moving ${duration(sum.moving)}")
                        val change = sum.score?.let { score -> prior.score?.let { score - it } }
                        if (change != null) Text("Change from prior period $change points")
                        val byHour = daily.filter { it.slot >= 0 }.groupBy { Instant.ofEpochSecond(it.minuteEpoch * 60).atZone(zone).hour }
                        val chart = if (n == 1) (0..23).map { byHour[it].orEmpty().fold(Totals()) { a, b -> a + b.totals() } } else points
                        HistoryBars(chart, if (n == 1) (0..23).map { "$it:00" } else dates.map { it.toString() })
                        Text("${sum.alerts} sustained tilt events")
                        if (sum.tracked > 0) Text("%.1f alerts per recorded hour".format(sum.alerts * 3_600_000.0 / sum.tracked))
                        val recovered = recordedEvents.filter { it.type == "recovery" }.mapNotNull { it.value.toLongOrNull() }.sorted()
                        if (recovered.isNotEmpty()) Text("Recent median recovery ${(recovered[(recovered.size - 1) / 2] + recovered[recovered.size / 2]) / 2.0} s")
                    }
                    Panel("Sessions and training") {
                        if (device.simulation || sessions.isEmpty()) Text("No sessions to display")
                        if (!device.simulation) sessions.take(10).forEach { s ->
                            Text("${stamp(s.started)} · ${s.ended?.let { duration(it - s.started) } ?: "In progress"}")
                        }
                        recordedEvents.filter { it.type == "training" }.take(5).forEach { Text("${stamp(it.time)} · ${it.value}") }
                    }
                } }
                composable("More") { Page("More") {
                    Panel("Explore") {
                        listOf("Device", "Settings", "Goals", "Coach").forEach { screen -> Button(onClick = { go(screen) }) { Text(screen) } }
                        if (unlocked) Button(onClick = { go("Developer") }) { Text("Developer diagnostics") }
                    }
                } }
                composable("Goals") { Page("Goals", "Your comfortable baseline") {
                    val goal = options.goal * 60_000L
                    val good = (0..29).map { if (device.simulation) 0L else days[today.minusDays(it.toLong())].orEmpty().sumOf { v -> v.goodMs } }
                    val streak = Analytics.streak(if (good[0] >= goal) good else good.drop(1), goal)
                    Panel("Daily target") {
                        Dial((total.good * 60.0 / goal).coerceAtMost(60.0), duration(total.good), "Target ${options.goal} min")
                        NumberField("Goal minutes", options.goal, 5..240, true, model::goal)
                    }
                    Panel("Milestones") {
                        Text("Current streak · $streak days")
                        Text("Days at goal this week · ${good.take(7).count { it >= goal }} / 7")
                        Text("Best logged day this month · ${duration(good.maxOrNull() ?: 0)}")
                        Text(if (good.any { it >= goal }) "Milestone earned · First goal day" else "First milestone · Reach one daily target")
                    }
                } }
                composable("Coach") { Page("Movement coach", "Optional wellness reminders") {
                    var seconds by remember { mutableIntStateOf(0) }
                    LaunchedEffect(seconds) { if (seconds > 0) { delay(1000); seconds-- } }
                    Panel("Take a movement break") {
                        Text(if (total.tracked >= 2_700_000) "You have recorded at least 45 minutes today. Consider a movement break."
                             else "Stand up or change position when it feels comfortable.")
                        Text("Look away from your screen and gently relax your shoulders.")
                        Button(onClick = { seconds = if (seconds > 0) 0 else 60 }) {
                            Text(if (seconds > 0) "Stop · $seconds s left" else "Start a one-minute break")
                        }
                    }
                } }
                composable("Device") { Page("Device", device.status) {
                    Panel("Connection") {
                        Button(onClick = scan, enabled = !device.scanning) { Text(if (device.scanning) "Scanning…" else "Scan for wearable") }
                        OutlinedButton(onClick = model::disconnect, enabled = device.label != null || device.scanning) { Text("Disconnect") }
                        for (item in device.candidates) OutlinedButton(onClick = { model.connect(item) }) {
                            Text("${item.name} · ${item.rssi} dBm · ${item.address}") }
                        Text(device.label ?: "Power the wearable, then scan. New firmware pairs during its two-minute window.")
                        TextButton(onClick = model::tapVersion) { Text("Firmware ${device.cap?.firmware ?: "—"} · Protocol 1") }
                        device.cap?.let { cap ->
                            Text("${Integer.bitCount(cap.sampling)} of ${Integer.bitCount(cap.configured)} IMU slots sampling")
                            Text("Tilt packets received · ${device.received}")
                            if (device.ready && cap.sampling == 0) {
                                Text("Bluetooth is receiving status. Check the IMU power, SDA, SCL and AD0.")
                            }
                        }
                        Text("Battery ${device.analog?.batteryPercent?.let { "$it%" } ?: "unavailable"}")
                        if (device.analog?.low == true) Text("Low battery", color = MaterialTheme.colorScheme.error)
                        device.system?.let { Text("Uptime ${duration(it.uptime)} · boots ${it.boots} · reset ${it.reset}") }
                        Text("Firmware updates use USB.")
                    }
                    if (device.extended) Panel("Wearable actions") {
                        var confirmed by remember { mutableStateOf<Int?>(null) }
                        OutlinedButton(enabled = device.canSend && ((device.personal?.hardware ?: 0) and 3) != 0,
                            onClick = { model.send(Protocol.IDENTIFY) }) { Text("Identify") }
                        OutlinedButton(enabled = device.canSend, onClick = { confirmed = Protocol.FORGET }) { Text("Forget bond") }
                        OutlinedButton(enabled = device.canSend, onClick = { confirmed = Protocol.RESET }) { Text("Reset wearable") }
                        confirmed?.let { action -> AlertDialog(onDismissRequest = { confirmed = null },
                            title = { Text(if (action == Protocol.RESET) "Reset wearable training and settings?" else "Remove the wearable bond?") },
                            confirmButton = { TextButton(onClick = { model.send(action, 0xA55A); confirmed = null }) { Text("Confirm") } },
                            dismissButton = { TextButton(onClick = { confirmed = null }) { Text("Cancel") } }) }
                    }
                    Panel("Sensor details") {
                        repeat(4) { id ->
                            Text("IMU ${id + 1} · ${sensorStatus(device, id)}")
                            device.health[id]?.let {
                                Text("Bus ${it.bus} · 0x${it.address.toString(16)} · AD0 ${it.ad0} · SDA ${it.sda ?: "—"} / SCL ${it.scl ?: "—"} · errors ${it.errors}")
                            }
                        }
                    }
                    Button(onClick = { model.simulation(!device.simulation) }) {
                        Text(if (device.simulation) "Exit simulation" else "Try simulation") }
                    Text(device.reply)
                } }
                composable("Settings") { Page("Settings") {
                    Panel("Appearance and phone") {
                        Choices(listOf("System", "Dark", "Light"), options.theme, model::theme)
                        Toggle("Phone vibration", options.vibrate, model::phone)
                        Toggle("Resume monitoring after phone restart", options.onBoot, model::onBoot)
                    }
                    Panel("Wearable alerts") {
                        NumberField("Sensitivity in degrees", device.settings?.thresholdCdeg?.div(100) ?: 15, 5..60, device.canSend) {
                            model.send(Protocol.SET_THRESHOLD, it * 100)
                        }
                        NumberField("Alert delay in seconds", device.settings?.dwellMs?.div(1000) ?: 2, 1..15, device.canSend) {
                            model.send(Protocol.SET_DWELL, it * 1000)
                        }
                        device.personal?.let { config ->
                            Toggle("Wearable vibration", config.feedback and 1 != 0, { model.send(Protocol.SET_FEEDBACK, config.feedback xor 1) },
                                device.canSend && config.hardware and 1 != 0)
                            Toggle("Wearable buzzer", config.feedback and 2 != 0, { model.send(Protocol.SET_FEEDBACK, config.feedback xor 2) },
                                device.canSend && config.hardware and 2 != 0)
                            Toggle("Quiet mode", config.feedback and 4 != 0, { model.send(Protocol.SET_FEEDBACK, config.feedback xor 4) }, device.canSend)
                            NumberField("Quiet start minute of day", config.quietStart, 0..1439, device.canSend) { model.send(Protocol.QUIET_START, it) }
                            NumberField("Quiet end minute of day", config.quietEnd, 0..1439, device.canSend) { model.send(Protocol.QUIET_END, it) }
                            OutlinedButton(onClick = { model.send(Protocol.ACKNOWLEDGE) }, enabled = device.canSend) { Text("Snooze wearable for 1 min") }
                        }
                        Text(device.reply)
                    }
                    Panel("Local data") {
                        NumberField("Days to retain", options.retention, 7..365, true, model::retention)
                        OutlinedButton(onClick = { export(false) }) { Text("Export CSV") }
                        OutlinedButton(onClick = { export(true) }) { Text("Export JSON") }
                        Text("Bluetooth and local storage. No account, analytics SDK or Internet access.")
                    }
                } }
                composable("Developer") { Page("Developer diagnostics", device.status) {
                    Panel("Transport") {
                        Text("${device.received} tilt frames · ${device.estimatedGaps} estimated gaps · ${device.invalid} invalid")
                        Text("RSSI ${device.rssi ?: "—"} dBm")
                        device.system?.let { Text("Heap ${it.heap} B · overruns ${it.misses} · watchdog ${it.watchdog}") }
                        device.analog?.let { Text("Flex mV ${it.flex.joinToString { n -> n?.toString() ?: "—" }} · battery mV ${it.batteryMv ?: "—"}") }
                        OutlinedButton(onClick = { diagnosticFile.launch("posture-diagnostics.txt") }) { Text("Export diagnostics") }
                    }
                    Panel("Raw samples") {
                        if (device.raw.isEmpty()) Text("No raw samples")
                        device.raw.toSortedMap().forEach { (id, raw) -> Text("IMU ${id + 1} · ${raw.axes.joinToString()}", fontFamily = FontFamily.Monospace) }
                    }
                    Panel("Simulation controls") {
                        Button(onClick = { model.simulation(!device.simulation) }) { Text(if (device.simulation) "Exit simulation" else "Start simulation") }
                        if (device.simulation) {
                            var selected by remember { mutableIntStateOf(0) }
                            Choices(listOf("Cycle", "Slouch", "Moving", "Sensor dropout"), selected) { selected = it; model.scenario(it) }
                        }
                    }
                    Panel("Recent Bluetooth events") { device.events.takeLast(12).reversed().forEach { Text(it) } }
                } }
            }
        }
    }
}

@Composable private fun Page(title: String, subtitle: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}
@Composable private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        content()
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Choices(names: List<String>, selected: Int, choose: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        names.forEachIndexed { i, name -> FilterChip(selected == i, { choose(i) }, label = { Text(name) }) }
    }
}
@Composable private fun Toggle(label: String, value: Boolean, setter: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, setter, enabled = enabled, modifier = Modifier.semantics { contentDescription = label })
    }
}
@Composable internal fun NumberField(label: String, initial: Int, range: IntRange, enabled: Boolean, save: (Int) -> Unit) {
    var text by remember(initial) { mutableStateOf(initial.toString()) }
    val entered = text.toIntOrNull()
    OutlinedTextField(text, { text = it.take(5) }, Modifier.fillMaxWidth(), enabled, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
    OutlinedButton(enabled = enabled && entered != null && entered in range, onClick = { entered?.let(save) }) { Text("Save") }
}
@Composable private fun Training(device: DeviceState, model: WearableViewModel) {
    var context by remember { mutableIntStateOf(device.personal?.active ?: 0) }
    val running = (device.cap?.calibrating ?: 0) != 0
    val sampling = Integer.bitCount(device.cap?.sampling ?: 0)
    Panel("Personal calibration") {
        if (device.extended) {
            Choices(profiles, context) { context = it }
            Text("Active profile · ${profiles.getOrNull(device.personal?.active ?: -1) ?: "—"}")
            val saved = device.personal?.masks?.getOrNull(context) ?: 0
            Text("${Integer.bitCount(saved)} saved neutral references")
            OutlinedButton(onClick = { model.send(Protocol.SELECT_PROFILE, context) }, enabled = device.canSend && !running) { Text("Use ${profiles[context]}") }
        }
        Text("Mount the sensors firmly and hold still in your neutral pose for three seconds.")
        Text(when {
            device.simulation -> "Connect the wearable to calibrate a real sensor."
            !device.ready -> device.status
            sampling == 0 -> "No IMU is sampling. Check slot status in Device."
            sampling == 1 -> "1 IMU available for neutral calibration"
            else -> "$sampling IMUs available for neutral calibration"
        })
        Button(onClick = { if (device.extended) model.send(Protocol.TRAIN_NEUTRAL, context) else model.send(Protocol.CALIBRATE) },
            enabled = device.canSend && !running && sampling > 0) { Text("Capture neutral") }
        if (device.extended) {
            Text("After saving neutral, you can capture a forward pose to train flexion tracking.")
            Button(onClick = { model.send(Protocol.TRAIN_BOW, context) },
                enabled = device.canSend && !running && (device.personal?.masks?.getOrNull(context) ?: 0) != 0) { Text("Capture forward pose") }
        }
        if (running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (device.angles.values.any { it.moving }) "Movement detected. Hold steady." else "Capturing steady samples")
        }
        if (device.reply.isNotBlank()) Text(device.reply)
    }
}

@Composable private fun Dial(angle: Double, value: String, label: String) {
    val progress by animateFloatAsState((abs(angle) / 60.0).toFloat().coerceIn(0f, 1f), label = "Tilt")
    val ring = MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.fillMaxWidth().height(190.dp).semantics { contentDescription = "$label, $value" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(153.dp)) {
            val stroke = Stroke(8.dp.toPx(), cap = StrokeCap.Round)
            drawArc(ring, -90f, 360f, false, style = stroke)
            drawArc(Brush.sweepGradient(gradient), -90f, 360f * progress, false, style = stroke)
        }
        Column(Modifier.widthIn(max = 128.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
    }
}
@Composable private fun Spine(device: DeviceState) {
    val slots = device.angles.keys.sorted().mapNotNull { aligned(device, it) }.filter { it.flexion != null }
    if (slots.size < 2 || slots.any { it.sequence != slots.first().sequence }) {
        val angle = slots.firstOrNull()?.flexion ?: device.first?.deviation
        Dial(angle ?: 0.0, degrees(angle), if (slots.isEmpty()) "Tilt from neutral" else "Flexion")
        Text("The schematic requires two trained sensors reporting the same sample cycle.")
        return
    }
    val track = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(230.dp).semantics { contentDescription = "Estimated back line" }) {
        val center = size.width * 0.43f
        drawLine(track, Offset(center, 12f), Offset(center, size.height - 12f), 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 9f)))
        val points = slots.map { Offset(center + sin((it.flexion ?: 0.0) * PI / 180.0).toFloat() * size.width * .35f,
            size.height * (.12f + .25f * it.id)) }
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            points.zipWithNext().forEach { (a, b) ->
                val mid = (a.y + b.y) / 2
                cubicTo(a.x, mid, b.x, mid, b.x, b.y)
            }
        }
        drawPath(path, Brush.verticalGradient(gradient), style = Stroke(4.dp.toPx()))
        points.forEach { drawCircle(gradient.first(), 5.dp.toPx(), it) }
    }
    Text("Estimated from sensor tilt. Anatomical curvature is unavailable.")
    var shown by remember { mutableStateOf(true) }
    Toggle("Show upper-to-lower flexion difference", shown, { shown = it })
    if (shown) Text(degrees(slots.first().slouch))
}
@Composable private fun HistoryBars(totals: List<Totals>, names: List<String>) {
    if (totals.isEmpty()) return
    var selection by remember(totals.size) { mutableIntStateOf(totals.lastIndex) }
    val max = totals.maxOf { it.tracked }.coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(130.dp).semantics { contentDescription = "Stacked posture duration chart" }) {
        val stride = size.width / totals.size
        for ((i, v) in totals.withIndex()) {
            var floor = size.height
            for ((time, color) in listOf(v.good to Color(0xFF34D399), v.tilted to Color(0xFFFB7185), v.moving to Color(0xFF38BDF8))) {
                val height = time.toFloat() / max * size.height
                drawRect(color, Offset(stride * i + 1, floor - height), Size((stride - 2).coerceAtLeast(1f), height))
                floor -= height
            }
        }
    }
    if (totals.size > 1) Slider(selection.toFloat(), { selection = it.roundToInt() }, valueRange = 0f..totals.lastIndex.toFloat(),
        steps = (totals.size - 2).coerceAtLeast(0), modifier = Modifier.semantics { contentDescription = "Select chart period" })
    val at = selection.coerceIn(totals.indices)
    Text("${names[at]} · ${duration(totals[at].tracked)} recorded")
}
private fun aligned(device: DeviceState, id: Int) =
    device.metrics[id]?.takeIf { it.sequence == device.angles[id]?.sequence && (device.personal == null || device.personal.active == it.profile) }
private fun sensorStatus(device: DeviceState, id: Int): String {
    val cap = device.cap ?: return "Unknown"
    return when {
        !cap.slot(cap.configured, id) -> "Disabled"
        cap.slot(cap.fault, id) -> "Sensor fault"
        cap.slot(cap.sampling, id) && !cap.slot(cap.calibrated, id) -> "Calibration required"
        cap.slot(cap.sampling, id) -> "Sampling"
        else -> "Sensor unavailable"
    }
}
private fun stateColor(state: Protocol.State) = when (state) {
    Protocol.State.NEUTRAL -> Color(0xFF34D399)
    Protocol.State.PENDING -> Color(0xFFFBBF24)
    Protocol.State.ALERT -> Color(0xFFFB7185)
    Protocol.State.MOVING -> Color(0xFF38BDF8)
    Protocol.State.UNKNOWN -> Color(0xFF64748B)
}
private fun degrees(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f°", it) } ?: "—"
private fun duration(ms: Long) = if (ms >= 60_000) "${ms / 60_000} min" else "${ms / 1000} s"
private fun stamp(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
