package com.camper.controller

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val needed = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    private var btOk by mutableStateOf(false)
    private var notifOk by mutableStateOf(false)
    private var serviceOn by mutableStateOf(false)

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshState() }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refreshState() {
        btOk = granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)
        notifOk = granted(Manifest.permission.POST_NOTIFICATIONS)
        serviceOn = Prefs.serviceEnabled(this)
        // Re-attach to a service that should be running (e.g. after the phone killed the process).
        if (btOk && serviceOn) startCamperService()
    }

    private fun startCamperService() {
        startForegroundService(Intent(this, CamperService::class.java))
    }

    private fun changeService(on: Boolean) {
        Prefs.setServiceEnabled(this, on)
        serviceOn = on
        if (on) startCamperService() else stopService(Intent(this, CamperService::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshState()
        val ble = CamperBle.get(this)
        setContent {
            CamperTheme {
                AppRoot(
                    ble = ble,
                    btOk = btOk,
                    notifOk = notifOk,
                    serviceOn = serviceOn,
                    onRequestPerms = { permLauncher.launch(needed) },
                    onServiceToggle = { on ->
                        if (on && !btOk) permLauncher.launch(needed) else changeService(on)
                    },
                    onAppSettings = {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                        )
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    // With background alerts off, still show live data while the app is on screen.
    override fun onStart() {
        super.onStart()
        if (btOk && !serviceOn) CamperBle.get(this).start()
    }

    override fun onStop() {
        super.onStop()
        if (!serviceOn) CamperBle.get(this).stop()
    }
}

@Composable
fun CamperTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(),
        content = content,
    )
}

@Composable
fun AppRoot(
    ble: CamperBle,
    btOk: Boolean,
    notifOk: Boolean,
    serviceOn: Boolean,
    onRequestPerms: () -> Unit,
    onServiceToggle: (Boolean) -> Unit,
    onAppSettings: () -> Unit,
) {
    val state by ble.state.collectAsState()
    var tab by remember { mutableStateOf(0) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TabButton("Status", tab == 0) { tab = 0 }
                TabButton("Settings", tab == 1) { tab = 1 }
            }
            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (tab == 0) {
                    StatusScreen(ble, state, now, btOk, notifOk, serviceOn, onRequestPerms, onServiceToggle)
                } else {
                    SettingsScreen(ble, state, btOk, notifOk, onRequestPerms, onAppSettings)
                }
            }
        }
    }
}

@Composable
fun TabButton(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick) { Text(label) }
    else OutlinedButton(onClick = onClick) { Text(label) }
}

@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
fun KeyValueRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Text(value, color = valueColor, fontWeight = FontWeight.Medium)
    }
}

private fun fmt(v: Double?, unit: String, digits: Int = 1): String =
    if (v == null) "—" else String.format("%.${digits}f %s", v, unit)

// ----------------------------------------------------------------------
// Status screen
// ----------------------------------------------------------------------
@Composable
fun StatusScreen(
    ble: CamperBle,
    s: CamperState,
    now: Long,
    btOk: Boolean,
    notifOk: Boolean,
    serviceOn: Boolean,
    onRequestPerms: () -> Unit,
    onServiceToggle: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    fun send(block: suspend () -> CmdResult) {
        scope.launch {
            message = "Sending..."
            message = block().message
        }
    }

    val connected = s.link == Link.Connected
    val sec = s.security
    val err = MaterialTheme.colorScheme.error

    Section("Connection") {
        val linkText = when (s.link) {
            Link.Connected -> "Connected"
            Link.Searching -> "Looking for the camper..."
            Link.NoDevice -> "No camper chosen yet: open Settings and tap Find camper"
            Link.BluetoothOff -> "Bluetooth is off"
            Link.Stopped -> "Background connection is off"
            Link.NeedsJoin -> "Waiting for you to join the controller"
        }
        Text(linkText, fontWeight = FontWeight.Medium)
        s.issue?.let { Text(it.text(), color = err, style = MaterialTheme.typography.bodySmall) }
        if (s.lastUpdateMs > 0) {
            val age = ((now - s.lastUpdateMs) / 1000).coerceAtLeast(0)
            Text("Last data ${age}s ago", style = MaterialTheme.typography.bodySmall)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Stay connected and alert me")
            Switch(checked = serviceOn, onCheckedChange = onServiceToggle)
        }
        if (!btOk || !notifOk) {
            Text(
                "Bluetooth and notification permissions are needed for background alerts.",
                color = err,
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = onRequestPerms) { Text("Grant permissions") }
        }
    }

    Section("Alarms") {
        if (sec == null) {
            Text("No data yet")
        } else {
            val active = Protocol.alarmNames(sec.active and Protocol.ALARM_MASK)
            val latchedOnly = Protocol.alarmNames(sec.latched and sec.active.inv() and Protocol.ALARM_MASK)
            if (active.isEmpty() && latchedOnly.isEmpty()) Text("No alarms")
            active.forEach { Text("NOW: $it", color = err, fontWeight = FontWeight.Bold) }
            latchedOnly.forEach { Text("Earlier: $it", color = err) }
            if (sec.latched != 0) {
                OutlinedButton(onClick = { send { ble.acknowledge() } }, enabled = connected) {
                    Text("Acknowledge")
                }
            }
        }
    }

    Section("Mode") {
        val current = sec?.mode ?: -1
        Protocol.MODE_NAMES.chunked(2).forEachIndexed { rowIdx, names ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEachIndexed { colIdx, name ->
                    val mode = rowIdx * 2 + colIdx
                    val modifier = Modifier.weight(1f)
                    if (mode == current) {
                        Button(onClick = {}, modifier = modifier, enabled = connected) { Text(name) }
                    } else {
                        OutlinedButton(
                            onClick = { send { ble.setMode(mode) } },
                            modifier = modifier,
                            enabled = connected,
                        ) { Text(name) }
                    }
                }
            }
        }
        Text(
            "Door and window alarms are armed only in Secured and Traveling.",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    Section("Doors and windows") {
        if (sec == null) {
            Text("No data yet")
        } else {
            Protocol.CONTACT_NAMES.forEachIndexed { i, name ->
                val open = (sec.contacts and (1 shl i)) != 0
                KeyValueRow(name, if (open) "OPEN" else "closed", if (open) err else Color.Unspecified)
            }
        }
    }

    Section("Power and climate") {
        // The controller's own supply feed. Low-battery alarms come from the charger's voltage and show under Alarms,
        // so this row is not coloured by them (on shore power the supply reads below the battery).
        KeyValueRow("Controller supply", fmt(s.power?.mainV, "V", 2))
        KeyValueRow("Panel", fmt(s.env?.panelF, "°F") + "  " + fmt(s.env?.humidity, "%", 0))
        KeyValueRow("Inside", fmt(s.env?.insideF, "°F"))
        KeyValueRow("Outside", fmt(s.env?.outsideF, "°F"))
    }

    BatterySection(s.battery, s.batteryOffered, s.info)
    SolarSection(s.solar, s.solarOffered)

    Section("Ventilation") {
        val o = s.outputs
        if (o == null) {
            Text("No data yet")
        } else {
            Text(
                "Running at ${o.fan} of 10" +
                    (if (o.autoOn) " (temperature control active)" else "") +
                    (if (o.panelFan) ", panel fan on" else ""),
            )
            var fanDraft by remember(o.manualFan) { mutableStateOf(o.manualFan.toFloat()) }
            Text("Manual speed: ${fanDraft.roundToInt()}")
            Slider(
                value = fanDraft,
                onValueChange = { fanDraft = it },
                onValueChangeFinished = { send { ble.setFan(fanDraft.roundToInt()) } },
                valueRange = 0f..10f,
                steps = 9,
                enabled = connected,
            )
            s.config?.let { cfg ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Cool above ${cfg.setpointF} °F")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { send { ble.setSetpoint((cfg.setpointF - 1).coerceIn(60, 160)) } },
                            enabled = connected,
                        ) { Text("−") }
                        OutlinedButton(
                            onClick = { send { ble.setSetpoint((cfg.setpointF + 1).coerceIn(60, 160)) } },
                            enabled = connected,
                        ) { Text("+") }
                    }
                }
            }
        }
    }

    Section("Light") {
        val o = s.outputs
        if (o == null) {
            Text("No data yet")
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Area light")
                Switch(
                    checked = o.lightOn,
                    onCheckedChange = { on -> send { ble.setLight(on, o.lightPct.coerceIn(1, 100)) } },
                    enabled = connected,
                )
            }
            var lightDraft by remember(o.lightPct) { mutableStateOf(o.lightPct.toFloat()) }
            Text("Brightness: ${lightDraft.roundToInt()}%")
            Slider(
                value = lightDraft,
                onValueChange = { lightDraft = it },
                onValueChangeFinished = { send { ble.setLight(true, lightDraft.roundToInt().coerceIn(1, 100)) } },
                valueRange = 1f..100f,
                enabled = connected,
            )
        }
    }

    Section("Backup camera") {
        val o = s.outputs
        if (o == null) {
            Text("No data yet")
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Camera power")
                Switch(
                    checked = o.cameraOn,
                    onCheckedChange = { on -> send { ble.setCamera(on) } },
                    enabled = connected,
                )
            }
            Text(
                "Switches off by itself when you change to Secured or Sleeping. " +
                    "If you turn it on again in those modes you get a reminder.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (message.isNotEmpty()) {
        Text(message, modifier = Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.Medium)
    }
}

// ----------------------------------------------------------------------
// Settings screen
// ----------------------------------------------------------------------
@Composable
fun SettingsScreen(
    ble: CamperBle,
    s: CamperState,
    btOk: Boolean,
    notifOk: Boolean,
    onRequestPerms: () -> Unit,
    onAppSettings: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hits by ble.scanHits.collectAsState()
    val scanning by ble.scanning.collectAsState()
    var address by remember { mutableStateOf(Prefs.address(ctx)) }
    var keyText by remember { mutableStateOf(Prefs.keyHex(ctx) ?: "") }
    var keyMessage by remember { mutableStateOf(if (Prefs.key(ctx) != null) "Key saved" else "No key saved") }
    var testMessage by remember { mutableStateOf("") }

    Section("Join controller") {
        Text(
            "Press the join button on the controller, then tap Connect (30 s). " +
                "Once joined, the phone reconnects by itself without the button.",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = { if (btOk) ble.join() else onRequestPerms() }) { Text("Connect") }
        s.issue?.let { Text(it.text(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    Section("Camper device") {
        Text("Chosen: ${address ?: "none"}")
        Button(
            onClick = { if (btOk) ble.startScan() else onRequestPerms() },
            enabled = !scanning,
        ) { Text(if (scanning) "Scanning..." else "Find camper") }
        hits.forEach { hit ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${hit.name ?: "Camper"}  ${hit.address}  ${hit.rssi} dBm", modifier = Modifier.weight(1f))
                OutlinedButton(onClick = {
                    ble.selectDevice(hit.address)
                    address = hit.address
                }) { Text("Use") }
            }
        }
        if (!scanning && hits.isEmpty()) {
            Text("Stand near the camper and tap Find camper.", style = MaterialTheme.typography.bodySmall)
        }
    }

    Section("Camper key") {
        Text(
            "Type 'key show' in the camper's USB console and enter the 32 characters here. " +
                "The key is needed only for sending commands; reading status needs none.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = keyText,
            onValueChange = { keyText = it.trim().take(32) },
            label = { Text("Key (32 hex characters)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = {
            val bytes = Protocol.hexToBytes(keyText)
            if (bytes != null && bytes.size == 16) {
                Prefs.setKeyHex(ctx, keyText.lowercase())
                keyMessage = "Key saved"
            } else {
                keyMessage = "That is not 32 hex characters (0-9, a-f)"
            }
        }) { Text("Save key") }
        Text(keyMessage)
        OutlinedButton(onClick = {
            testMessage = if (Protocol.selfTest()) "Crypto self-test passed" else "Crypto self-test FAILED"
        }) { Text("Run crypto self-test") }
        if (testMessage.isNotEmpty()) Text(testMessage)
    }

    LimitsSection(ble, s)

    Section("Background alerts") {
        Text(
            "For reliable alerts while travelling, set this app's battery usage to Unrestricted " +
                "(Samsung: Battery, then Unrestricted) and turn off 'Put unused apps to sleep'.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onAppSettings) { Text("Open app settings") }
        if (!notifOk) {
            Text("Notifications are not allowed yet.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = onRequestPerms) { Text("Grant permissions") }
        }
    }

    s.info?.let { info ->
        Section("Camper firmware") {
            KeyValueRow("Version", "${info.fwMajor}.${info.fwMinor}")
            KeyValueRow("Uptime", "${info.uptimeS / 3600} h ${(info.uptimeS / 60) % 60} min")
            KeyValueRow("Last reset reason", Protocol.resetReasonName(info.resetReason))
        }
    }
}

// ----------------------------------------------------------------------
// Limits editor: cooling setpoint and low-battery thresholds
// ----------------------------------------------------------------------
/** "3 d 4 h", "12 h 5 min" or "45 min". */
private fun durationText(minutes: Int): String = when {
    minutes >= 24 * 60 -> "${minutes / (24 * 60)} d ${minutes / 60 % 24} h"
    minutes >= 60 -> "${minutes / 60} h ${minutes % 60} min"
    else -> "$minutes min"
}

/** Victron SmartShunt (firmware 0.8+). Status only: the app raises no alerts from the shunt. */
@Composable
fun BatterySection(bat: Protocol.Battery?, offered: Boolean, info: Protocol.Info?) {
    // Firmware older than 0.8 has no shunt support: show nothing rather than a card that can never fill in.
    if (!offered && (info == null || !Protocol.supportsBattery(info))) return
    val err = MaterialTheme.colorScheme.error
    Section("Battery (SmartShunt)") {
        when {
            !offered -> Text("The phone's saved service list for the camper is out of date (no battery entry). Turn Bluetooth off and on, or clear the Bluetooth app's cache, then reconnect.")
            bat == null -> Text("No data yet")
            bat.status == 0 -> Text("No SmartShunt key set. On the controller's USB console: skey set <32 hex characters from VictronConnect>")
            bat.status == 1 -> Text("Looking for the shunt. Check that Instant readout is on for the SmartShunt in VictronConnect.")
            bat.status == 3 -> Text("A Victron battery monitor is nearby but the key does not match. Copy the key from the SmartShunt itself, not from the charger.")
            else -> {
                val age = bat.ageS ?: Int.MAX_VALUE
                if (age > 60) {
                    Text("Looking for the shunt: no recent reading (last heard ${age / 60} min ago). The values below are old.")
                }
                KeyValueRow("State of charge", fmt(bat.socPct, "%"))
                bat.socPct?.let { pct ->
                    LinearProgressIndicator(
                        progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val amps = bat.currentA
                val currentText = when {
                    amps == null -> "—"
                    else -> {
                        val dir = when {
                            amps > 0.05 -> "charging"
                            amps < -0.05 -> "discharging"
                            else -> "idle"
                        }
                        val watts = bat.battV?.let { String.format(java.util.Locale.getDefault(), ", %.0f W", kotlin.math.abs(amps * it)) } ?: ""
                        String.format(java.util.Locale.getDefault(), "%.2f A (%s%s)", amps, dir, watts)
                    }
                }
                KeyValueRow("Current", currentText)
                KeyValueRow(
                    "Time to go",
                    when {
                        bat.minutesToGo != null -> durationText(bat.minutesToGo)
                        amps != null && amps >= 0 -> "Not discharging"
                        else -> "—"
                    },
                )
                if (bat.alarm == 0) {
                    KeyValueRow("Shunt alarm", "None")
                } else {
                    KeyValueRow("Shunt alarm", Protocol.shuntAlarmNames(bat.alarm).joinToString(", "), err)
                }
                KeyValueRow("Consumed", fmt(bat.consumedAh, "Ah"))
                KeyValueRow("Battery (shunt)", fmt(bat.battV, "V", 2))
                when (bat.aux) {
                    Protocol.Aux.TEMPERATURE_F -> KeyValueRow("Battery temperature", fmt(bat.auxValue, "°F"))
                    Protocol.Aux.STARTER_V -> KeyValueRow("Starter battery", fmt(bat.auxValue, "V", 2))
                    Protocol.Aux.MIDPOINT_V -> KeyValueRow("Midpoint", fmt(bat.auxValue, "V", 2))
                    Protocol.Aux.NONE -> {}
                }
            }
        }
    }
}

@Composable
fun SolarSection(sol: Protocol.Solar?, offered: Boolean) {
    Section("Solar charger (Victron)") {
        when {
            !offered -> Text("The phone's saved service list for the camper is out of date (no solar entry). Turn Bluetooth off and on, or clear the Bluetooth app's cache, then reconnect.")
            sol == null -> Text("No data yet")
            sol.status == 0 -> Text("No Victron key set. On the controller's USB console: vkey set <32 hex characters from VictronConnect>")
            sol.status == 1 -> Text("Looking for the charger. Check that Instant readout is on in VictronConnect.")
            sol.status == 3 -> Text("A Victron device is nearby but the key does not match. Re-copy the key from VictronConnect.")
            else -> {
                val age = sol.ageS ?: Int.MAX_VALUE
                if (age > 120) {
                    Text("No recent reading from the charger (last heard ${age / 60} min ago).")
                }
                KeyValueRow("State", Protocol.chargeStateName(sol.state))
                if (sol.error != 0 && sol.error != 0xFF) {
                    KeyValueRow("Error", Protocol.chargerErrorName(sol.error), MaterialTheme.colorScheme.error)
                }
                KeyValueRow("Solar power", sol.pvW?.let { "$it W" } ?: "-")
                KeyValueRow("Charge current", fmt(sol.currentA, "A"))
                KeyValueRow("Battery (charger)", fmt(sol.battV, "V", 2))
                KeyValueRow("Yield today", sol.yieldWh?.let { String.format("%.2f kWh", it / 1000.0) } ?: "-")
            }
        }
    }
}

@Composable
fun StepperRow(label: String, value: String, enabled: Boolean, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onMinus, enabled = enabled) { Text("−") }
        Text(value, fontWeight = FontWeight.Medium)
        OutlinedButton(onClick = onPlus, enabled = enabled) { Text("+") }
    }
}

private fun voltsText(mv: Int): String = String.format("%.2f V", mv / 1000.0)

/** One alarm level: it triggers below [setMv0] and clears again above [clrMv0]. */
@Composable
fun VoltageLimit(title: String, setMv0: Int, clrMv0: Int, enabled: Boolean, onApply: (Int, Int) -> Unit) {
    var set by remember(setMv0, clrMv0) { mutableStateOf(setMv0) }
    var clr by remember(setMv0, clrMv0) { mutableStateOf(clrMv0) }
    Text(title, fontWeight = FontWeight.Bold)
    StepperRow(
        "Alarm when below", voltsText(set), enabled,
        { set = (set - 50).coerceAtLeast(10000) },
        {
            set = (set + 50).coerceAtMost(14000)
            if (clr <= set) clr = set + 50
        },
    )
    StepperRow(
        "Clears when above", voltsText(clr), enabled,
        { clr = (clr - 50).coerceAtLeast(set + 50) },
        { clr = (clr + 50).coerceAtMost(14500) },
    )
    Button(onClick = { onApply(set, clr) }, enabled = enabled && (set != setMv0 || clr != clrMv0)) {
        Text("Apply")
    }
}

@Composable
fun DrawLimit(limitMa0: Int, enabled: Boolean, onApply: (Int) -> Unit) {
    var ma by remember(limitMa0) { mutableStateOf(limitMa0) }
    Text("Power draw while Secured", fontWeight = FontWeight.Bold)
    StepperRow(
        "Alarm above", String.format("%.1f A", ma / 1000.0), enabled,
        { ma = (ma - 100).coerceAtLeast(100) },
        { ma = (ma + 100).coerceAtMost(10000) },
    )
    Text(
        "Raises an alarm if the battery discharges faster than this for 5 minutes while Secured. " +
            "Solar charging offsets a load, so only the net current counts.",
        style = MaterialTheme.typography.bodySmall,
    )
    Button(onClick = { onApply(ma) }, enabled = enabled && ma != limitMa0) { Text("Apply draw limit") }
}

@Composable
fun LimitsSection(ble: CamperBle, s: CamperState) {
    val cfg = s.config
    val connected = s.link == Link.Connected
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    fun send(block: suspend () -> CmdResult) {
        scope.launch {
            message = "Sending..."
            message = block().message
        }
    }

    Section("Limits") {
        if (cfg == null) {
            Text("Connect to the camper to see and change its limits.")
        } else {
            var sp by remember(cfg.setpointF) { mutableStateOf(cfg.setpointF) }
            Text("Cooling", fontWeight = FontWeight.Bold)
            StepperRow(
                "Fans start above", "$sp °F", connected,
                { sp = (sp - 1).coerceAtLeast(60) },
                { sp = (sp + 1).coerceAtMost(160) },
            )
            Text(
                "Fans ease off 3 °F below this. The panel over-temperature alarm trips 20 °F above it.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = { send { ble.setSetpoint(sp) } },
                enabled = connected && sp != cfg.setpointF,
            ) { Text("Apply cooling limit") }

            VoltageLimit(
                "Battery warning",
                (cfg.warnSetV * 1000).roundToInt(), (cfg.warnClrV * 1000).roundToInt(), connected,
            ) { a, b -> send { ble.setVoltageLimits(false, a, b) } }

            VoltageLimit(
                "Battery critical",
                (cfg.critSetV * 1000).roundToInt(), (cfg.critClrV * 1000).roundToInt(), connected,
            ) { a, b -> send { ble.setVoltageLimits(true, a, b) } }

            Text(
                "A battery alarm needs the solar charger's battery voltage to stay past its limit for 60 seconds. " +
                    "No charger reading means no voltage alarm. " +
                    "Keep the critical level below the warning level.",
                style = MaterialTheme.typography.bodySmall,
            )

            // Firmware 0.11 or newer. Older firmware sends no draw limit, so the control is hidden.
            cfg.drawLimitA?.let { limitA ->
                DrawLimit((limitA * 1000).roundToInt(), connected) { ma -> send { ble.setDrawLimit(ma) } }
            }
        }
        if (message.isNotEmpty()) Text(message, fontWeight = FontWeight.Medium)
    }
}
