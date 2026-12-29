package com.tandembuds.app

import android.Manifest
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private var allowed by mutableStateOf(false)

    /** People who allowed an earlier version have not been asked for this part of "Nearby devices" yet. */
    private val askScan = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Pods.canUseBluetooth(this) && !Pods.canScan(this)) askScan.launch(Manifest.permission.BLUETOOTH_SCAN)
        enableEdgeToEdge()
        setContent {
            val c = LocalContext.current
            MaterialTheme(if (isSystemInDarkTheme()) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)) {
                Surface(Modifier.fillMaxSize()) { Screen(allowed) { onResume() } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        allowed = Pods.canUseBluetooth(this)
        Pods.checkBluetooth(this)
        HdMic.current?.update()
        Pods.startIfConnected(this)
    }
}

@Composable
private fun Screen(allowed: Boolean, recheck: () -> Unit) {
    val s by Pods.state.collectAsState()
    val bluetooth by Pods.bluetooth.collectAsState()
    Column(
        Modifier.verticalScroll(rememberScrollState()).safeDrawingPadding().padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                if (s.link == Connection.READY) Rename(s.name)
            }
            Text(
                if (!bluetooth) "Bluetooth is off" else when (s.link) {
                    Connection.READY -> when (s.worn) { 2 -> "Connected · both in ear"; 1 -> "Connected · one in ear"; else -> "Connected" }
                    Connection.CONNECTING -> "Connecting…"
                    Connection.FAILED -> "Could not open the control connection"
                    Connection.DISCONNECTED -> "Not connected to this phone"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            !allowed -> Permission(recheck)
            !bluetooth -> BluetoothOff()
            s.link == Connection.READY -> Controls(s)
            s.link != Connection.CONNECTING -> NotConnected(s.link)
        }
        if (allowed) VoiceRecorder(s.link == Connection.READY)
        HdMicrophone()
        Behaviour(s)
        if (allowed) Shortcuts()
    }
}

@Composable
private fun Permission(done: () -> Unit) {
    val c = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) { r ->
        refused = r[Manifest.permission.BLUETOOTH_CONNECT] != true
        done()
    }
    Section {
        Text("TandemBuds needs the Nearby devices permission to talk to your AirPods.")
        Button({
            if (refused) c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)))
            else ask.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        }) { Text(if (refused) "Open app settings" else "Allow") }
    }
}

@Composable
private fun BluetoothOff() {
    val turnOn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    Section { Button({ turnOn.launch(Pods.turnOnBluetooth) }) { Text("Turn on Bluetooth") } }
}

@Composable
private fun VoiceRecorder(connected: Boolean) {
    val c = LocalContext.current
    val r by Recorder.state.collectAsState()
    var saved by remember { mutableStateOf(emptyList<Recording>()) }
    var all by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Recording?>(null) }
    LaunchedEffect(r.changes) { saved = withContext(Dispatchers.IO) { Recorder.list(c) } }
    if (!connected && !r.on && saved.isEmpty()) return
    Section("Voice recorder") {
        Text("Records in HD with the AirPods' microphone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (r.on) {
            var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
            LaunchedEffect(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(250) } }
            Button(Recorder::stop, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) {
                Text(r.since?.let { "Stop  ·  ${DateUtils.formatElapsedTime(maxOf(0, now - it) / 1000)}" } ?: "Starting…")
            }
        } else if (connected) Button({ Recorder.start(c) }) { Text("Record") }
        r.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        for (x in if (all) saved else saved.take(3)) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(x.name.removePrefix("AirPods "), style = MaterialTheme.typography.bodyMedium)
                Text(DateUtils.formatElapsedTime(x.ms / 1000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            fun open(i: Intent) = try { c.startActivity(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: ActivityNotFoundException) { }
            IconButton({ open(Intent(Intent.ACTION_VIEW).setDataAndType(x.uri, "audio/mp4")) }) { Icon(Icons.Rounded.PlayArrow, "Play") }
            IconButton({
                open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, x.uri)
                    .apply { clipData = ClipData.newRawUri(null, x.uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            }) { Icon(Icons.Rounded.Share, "Share") }
            IconButton({ deleting = x }) { Icon(Icons.Rounded.Delete, "Delete") }
        }
        if (saved.size > 3) TextButton({ all = !all }) { Text(if (all) "Show fewer" else "Show all ${saved.size}") }
        if (saved.isNotEmpty()) Text("Saved in Recordings/TandemBuds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    deleting?.let { x ->
        AlertDialog({ deleting = null }, title = { Text("Delete this recording?") }, text = { Text(x.name) },
            confirmButton = { TextButton({ Recorder.delete(c, x); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

@Composable
private fun HdMicrophone() {
    val c = LocalContext.current
    val o = remember { Options(c) }
    var on by remember { mutableStateOf(o.hdMic) }
    val live by HdMic.status.collectAsState()
    var checks by remember { mutableIntStateOf(0) }
    // Shizuku is set up in another app, so look again on return.
    LifecycleResumeEffect(Unit) { checks++; onPauseOrDispose { } }
    DisposableEffect(Unit) {
        val came = Shizuku.OnBinderReceivedListener { checks++ }
        val answered = Shizuku.OnRequestPermissionResultListener { _, _ -> checks++ }
        Shizuku.addBinderReceivedListenerSticky(came)
        Shizuku.addRequestPermissionResultListener(answered)
        onDispose { Shizuku.removeBinderReceivedListener(came); Shizuku.removeRequestPermissionResultListener(answered) }
    }
    val setup = remember(on, checks, live) { HdMic.setup(c, o) }
    Section {
        Toggle("HD microphone", "Calls and voice notes use the AirPods' better sound", on) { on = it; o.hdMic = it; HdMic.current?.update() }
        fun open(uri: String) = c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
        if (on) when (setup) {
            MicStatus.NO_SHIZUKU -> Step("This needs the free Shizuku app.", "Get Shizuku") { open("https://shizuku.rikka.app/download/") }
            MicStatus.SHIZUKU_STOPPED -> Step("Shizuku is not running. Start it there; this is needed again after each restart of the phone.", "Open Shizuku") {
                c.packageManager.getLaunchIntentForPackage(HdMic.SHIZUKU)?.let(c::startActivity)
            }
            MicStatus.NOT_ALLOWED -> Step("Allow TandemBuds to use Shizuku.", "Allow") {
                if (Shizuku.shouldShowRequestPermissionRationale()) c.packageManager.getLaunchIntentForPackage(HdMic.SHIZUKU)?.let(c::startActivity)
                else Shizuku.requestPermission(1)
            }
            else -> Text(
                when (live) {
                    MicStatus.READY -> "Ready. It starts when an app records or you join a call."
                    MicStatus.IN_USE -> "In use now."
                    MicStatus.FAILED -> "The AirPods' sound did not start, so apps use their usual microphone."
                    else -> "Put an AirPod in your ear to use it."
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (on) Text("App calls then always play in the AirPods, not the speaker. Normal phone calls are not changed.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Step(text: String, button: String, act: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(act) { Text(button) }
}

@Composable
private fun NotConnected(link: Connection) {
    val c = LocalContext.current
    val asking = Pods.moving.collectAsState().value != null
    val refused = Pods.moveFailed.collectAsState().value == Move.HERE
    Section {
        if (link != Connection.FAILED) Button({
            Pods.useHere(c)
        }, enabled = !asking) { Text(if (asking) "Connecting…" else "Use on this phone") }
        Text(
            if (refused) "The AirPods did not connect. Take them out of the case, then try again or use Bluetooth settings."
            else if (link == Connection.FAILED) "Sound still works. If CAPod or LibrePods is installed, remove it, because only one app can control the AirPods. Then reconnect them."
            else "This also works while another device is using them."
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Bluetooth settings") }
            if (link == Connection.FAILED) OutlinedButton({ Pods.startIfConnected(c) }) { Text("Try again") }
        }
    }
}

@Composable
private fun Controls(s: PodState) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BatteryTile("Left", s.left, Modifier.weight(1f))
        BatteryTile("Right", s.right, Modifier.weight(1f))
        BatteryTile("Case", s.case, Modifier.weight(1f))
    }
    SwitchToLaptop()
    s.shownMode?.let { mode ->
        Section("Noise control") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in Mode.entries) ModeButton(m, m == mode, Modifier.weight(1f))
            }
            if (s.modeRefused) Text(
                if (s.worn == 0) "Put an AirPod in your ear to change mode." else "The AirPods did not accept that mode.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (mode == Mode.ADAPTIVE && s.adaptiveNoise != null)
                Level("Noise blocked", s.adaptiveNoise) { Pods.setAdaptiveNoise(it) }
        }
    }
    s.conversation?.let { on ->
        Section {
            Toggle("Conversation Awareness", "Lets voices in when you start talking", on) { Pods.setConversation(it) }
        }
    }
    s.eq?.let { eq ->
        Section {
            Toggle("Equalizer", "Saved on the AirPods", eq.on) { Pods.setEq(eq.copy(on = it)) }
            if (eq.on) {
                Level("Bass", eq.low) { Pods.setEq(eq.copy(low = it)) }
                Level("Mids", eq.mid) { Pods.setEq(eq.copy(mid = it)) }
                Level("Treble", eq.high) { Pods.setEq(eq.copy(high = it)) }
            }
        }
    }
    OnTheAirPods(s)
}

@Composable
private fun Rename(now: String) {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(Icons.Rounded.Edit, "Rename AirPods") }
    if (!open) return
    var name by remember { mutableStateOf(now) }
    val clean = name.trim()
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Rename AirPods") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true)
                Text("Saved on the AirPods. Bluetooth settings on your devices can keep showing the old name.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ Pods.rename(clean); open = false },
                enabled = clean.toByteArray().size in 1..Aap.MAX_NAME && clean.none(Char::isISOControl)) { Text("Save") }
        },
        dismissButton = { TextButton({ open = false }) { Text("Cancel") } },
    )
}

/** Settings kept on the AirPods. Each one only appears if the AirPods report it. */
@Composable
private fun OnTheAirPods(s: PodState) {
    if (Setting.entries.none { it in s.settings }) return
    Section("AirPods settings") {
        s.settings[Setting.PERSONALIZED_VOLUME]?.let {
            Toggle("Personalized volume", "Adjusts the volume to your surroundings", it == 1) { on -> Pods.set(Setting.PERSONALIZED_VOLUME, if (on) 1 else 2) }
        }
        s.settings[Setting.ONE_BUD_NOISE_CANCELLATION]?.let {
            Toggle("Noise cancelling with one AirPod", "When only one is in your ear", it == 1) { on -> Pods.set(Setting.ONE_BUD_NOISE_CANCELLATION, if (on) 1 else 2) }
        }
        s.settings[Setting.SLEEP_DETECTION]?.let {
            Toggle("Pause when I fall asleep", "The AirPods decide when you are asleep", it == 1) { on -> Pods.set(Setting.SLEEP_DETECTION, if (on) 1 else 2) }
        }
        s.settings[Setting.TONE_VOLUME]?.let { Level("Tone volume", it, 15) { v -> Pods.set(Setting.TONE_VOLUME, v) } }
        s.settings[Setting.PRESS_SPEED]?.let {
            Choice("Press speed", listOf("Default", "Slower", "Slowest"), it) { i -> Pods.set(Setting.PRESS_SPEED, i) }
        }
        s.settings[Setting.HOLD_TIME]?.let {
            Choice("Press and hold time", listOf("Default", "Shorter", "Shortest"), it) { i -> Pods.set(Setting.HOLD_TIME, i) }
        }
        s.settings[Setting.CALL_PRESSES]?.let {
            Choice("One press during a call", listOf("Mutes me", "Ends the call"), 3 - it) { i -> Pods.set(Setting.CALL_PRESSES, 3 - i) }
            Text("Two presses do the other.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(title: String, options: List<String>, selected: Int, pick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                SegmentedButton(i == selected, { pick(i) }, SegmentedButtonDefaults.itemShape(i, options.size), icon = {}) { Text(label, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun SwitchToLaptop() {
    val c = LocalContext.current
    val asking = Pods.moving.collectAsState().value != null
    val failed = Pods.moveFailed.collectAsState().value == Move.TO_COMPUTER
    if (Link.computers(c).isEmpty()) {
        Text("To switch from here, pair this phone with your laptop in Bluetooth settings.", style = MaterialTheme.typography.bodySmall)
        return
    }
    Button({ Pods.sendToComputer(c) }, Modifier.fillMaxWidth(), enabled = !asking) { Text(if (asking) "Moving…" else "Switch to laptop") }
    if (failed) Text("The laptop did not answer. Check that Bluetooth is on and TandemBuds is running there.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Shortcuts() {
    val c = LocalContext.current
    Section("Shortcuts") {
        Text("Change mode without opening the app.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                AppWidgetManager.getInstance(c).requestPinAppWidget(ComponentName(c, PodWidget::class.java), null, null)
            }) { Text("Add widget") }
            OutlinedButton({
                c.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(c, ModeTile::class.java), "AirPods mode", Icon.createWithResource(c, R.drawable.ic_buds), c.mainExecutor) {}
            }) { Text("Add quick setting") }
        }
    }
}

@Composable
private fun Behaviour(s: PodState) {
    val c = LocalContext.current
    val o = remember { Options(c) }
    var pause by remember { mutableStateOf(o.autoPause) }
    var quiet by remember { mutableStateOf(o.quietWhenTalking) }
    var popup by remember { mutableStateOf(o.casePopup) }
    var gestures by remember { mutableStateOf(o.headGestures && Pods.canAnswerCalls(c)) }
    var gesturesRefused by remember { mutableStateOf(false) }
    val askOverlay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        popup = Settings.canDrawOverlays(c); o.casePopup = popup
    }
    val askCalls = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        gestures = Pods.canAnswerCalls(c); o.headGestures = gestures; gesturesRefused = !gestures
    }
    Section("On this phone") {
        Toggle("Pause when I take one out", "Plays again when you put it back", pause) { pause = it; o.autoPause = it }
        Toggle("Lower music when I talk", "Needs Conversation Awareness", quiet) { quiet = it; o.quietWhenTalking = it }
        Toggle("Battery pop-up when the case opens", "Shows over other apps", popup) {
            if (it && !Settings.canDrawOverlays(c))
                askOverlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", c.packageName, null)))
            else { popup = it; o.casePopup = it }
        }
        Toggle("Answer calls with my head", "Nod to answer, shake to decline. Phone calls only", gestures) {
            if (it && !Pods.canAnswerCalls(c)) askCalls.launch(Pods.CALL_PERMISSIONS)
            else { gestures = it; o.headGestures = it }
        }
        if (gesturesRefused) Text("Allow the Phone permission in Android's settings for TandemBuds, then turn this on again.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (s.motionService != null) TryGestures()
    }
}

/** Lets people practise without a call. */
@Composable
private fun TryGestures() {
    val scope = rememberCoroutineScope()
    var watching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton({
            watching = true
            scope.launch {
                result = when (Pods.awaitGesture(10_000)) {
                    Gesture.NOD -> "Nod: would answer"
                    Gesture.SHAKE -> "Shake: would decline"
                    null -> "No nod or shake noticed"
                }
                watching = false
            }
        }, enabled = !watching) { Text("Try it") }
        Text(if (watching) "Nod or shake your head now…" else result)
    }
}

@Composable
private fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun BatteryTile(name: String, b: Battery?, modifier: Modifier) {
    val low = b != null && b.percent <= 20 && !b.charging
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(b?.let { "${it.percent}%" } ?: "–", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(
                progress = { (b?.percent ?: 0) / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                drawStopIndicator = {},
            )
            Text(if (b?.charging == true) "Charging" else if (b?.remembered == true) "Last known\n${Options(LocalContext.current).lastCaseTime(LocalContext.current).takeIf { it != "known" }.orEmpty()}".trim() else " ",
                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
        }
    }
}

private val Mode.icon: ImageVector
    get() = when (this) {
        Mode.OFF -> Icons.Rounded.NoiseControlOff
        Mode.NOISE_CANCELLATION -> Icons.Rounded.NoiseAware
        Mode.ADAPTIVE -> Icons.Rounded.AutoAwesome
        Mode.TRANSPARENCY -> Icons.Rounded.Hearing
    }

@Composable
private fun ModeButton(m: Mode, selected: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.selectable(selected, role = Role.RadioButton) { Pods.setMode(m) },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(shape = RoundedCornerShape(20.dp), color = if (selected) colors.primary else colors.surfaceContainerHighest,
            contentColor = if (selected) colors.onPrimary else colors.onSurface) {
            Box(Modifier.fillMaxWidth().height(56.dp), Alignment.Center) { Icon(m.icon, null) }
        }
        Text(m.label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            color = if (selected) colors.primary else Color.Unspecified)
    }
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }
}

/** Slider that sends its value once, when released. */
@Composable
private fun Level(title: String, value: Int, min: Int = 0, set: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${v.toInt()}%", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(v, { v = it }, valueRange = min.toFloat()..100f, onValueChangeFinished = { set(v.toInt()) })
    }
}
