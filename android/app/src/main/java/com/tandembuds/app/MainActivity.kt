package com.tandembuds.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var allowed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        Pods.startIfConnected(this)
    }
}

@Composable
private fun Screen(allowed: Boolean, recheck: () -> Unit) {
    val s by Pods.state.collectAsState()
    Column(
        Modifier.verticalScroll(rememberScrollState()).safeDrawingPadding().padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(s.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(
                when (s.link) {
                    Link.READY -> when (s.worn) { 2 -> "Connected · both in ear"; 1 -> "Connected · one in ear"; else -> "Connected" }
                    Link.CONNECTING -> "Connecting…"
                    Link.FAILED -> "Could not open the control connection"
                    Link.DISCONNECTED -> "Not connected to this phone"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            !allowed -> Permission(recheck)
            s.link == Link.READY -> Controls(s)
            s.link != Link.CONNECTING -> NotConnected(s.link)
        }
        Behaviour()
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
        Text("TandemBuds needs the Nearby devices permission to talk to your AirPods. Notifications show battery and mode buttons.")
        Button({
            if (refused) c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)))
            else ask.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS))
        }) { Text(if (refused) "Open app settings" else "Allow") }
    }
}

@Composable
private fun NotConnected(link: Link) {
    val c = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    if (asking) LaunchedEffect(Unit) { delay(12_000); asking = false; refused = true }
    Section {
        if (link != Link.FAILED) Button({
            asking = true; refused = false
            Pods.useHere(c) { ok -> if (!ok) { asking = false; refused = true } }
        }, enabled = !asking) { Text(if (asking) "Connecting…" else "Use on this phone") }
        Text(
            if (refused) "The AirPods did not connect. Take them out of the case, then try again or use Bluetooth settings."
            else if (link == Link.FAILED) "Sound still works. If CAPod or LibrePods is installed, remove it, because only one app can control the AirPods. Then reconnect them."
            else "This also works while another device is using them."
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Bluetooth settings") }
            if (link == Link.FAILED) OutlinedButton({ Pods.startIfConnected(c) }) { Text("Try again") }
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
    s.mode?.let { mode ->
        Section("Noise control") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in Mode.entries) ModeButton(m, m == mode, Modifier.weight(1f))
            }
            if (mode == Mode.ADAPTIVE && s.adaptiveNoise != null)
                Level("Noise blocked", s.adaptiveNoise) { Pods.send(Aap.setAdaptiveNoise(it)) }
        }
    }
    s.conversation?.let { on ->
        Section {
            Toggle("Conversation Awareness", "Lets voices in when you start talking", on) { Pods.send(Aap.setConversation(it)) }
        }
    }
    s.eq?.let { eq ->
        Section {
            Toggle("Equalizer", "Saved on the AirPods", eq.on) { Pods.send(Aap.setEq(eq.copy(on = it))) }
            if (eq.on) {
                Level("Bass", eq.low) { Pods.send(Aap.setEq(eq.copy(low = it))) }
                Level("Mids", eq.mid) { Pods.send(Aap.setEq(eq.copy(mid = it))) }
                Level("Treble", eq.high) { Pods.send(Aap.setEq(eq.copy(high = it))) }
            }
        }
    }
}

@Composable
private fun Behaviour() {
    val c = LocalContext.current
    val o = remember { Options(c) }
    var pause by remember { mutableStateOf(o.autoPause) }
    var quiet by remember { mutableStateOf(o.quietWhenTalking) }
    var low by remember { mutableStateOf(o.lowBattery) }
    Section("On this phone") {
        Toggle("Pause when I take one out", "Plays again when you put it back", pause) { pause = it; o.autoPause = it }
        Toggle("Lower music when I talk", "Needs Conversation Awareness", quiet) { quiet = it; o.quietWhenTalking = it }
        Toggle("Low battery alerts", "At 20% and 10%", low) { low = it; o.lowBattery = it }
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
            Text(if (b?.charging == true) "Charging" else " ", style = MaterialTheme.typography.labelSmall)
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
        modifier.selectable(selected, role = Role.RadioButton) { Pods.send(Aap.setMode(m)) },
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
private fun Level(title: String, value: Int, set: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text("${v.toInt()}%", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(v, { v = it }, valueRange = 0f..100f, onValueChangeFinished = { set(v.toInt()) })
    }
}
