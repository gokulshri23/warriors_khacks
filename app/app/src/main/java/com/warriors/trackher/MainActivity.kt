package com.warriors.trackher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) { HomeScreen() }
            }
        }
    }
}

private fun startProtection(context: Context) {
    ContextCompat.startForegroundService(context, Intent(context, TrackerService::class.java))
}

private fun stopProtection(context: Context) {
    Prefs(context).protecting = false
    context.stopService(Intent(context, TrackerService::class.java))
}

@Composable
fun HomeScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }

    var name by remember { mutableStateOf(prefs.name) }
    var contacts by remember { mutableStateOf(prefs.contacts) }
    var server by remember { mutableStateOf(prefs.serverUrl) }
    var override by remember { mutableStateOf(prefs.zoneOverride) }
    var protecting by remember { mutableStateOf(prefs.protecting) }
    var zoneText by remember { mutableStateOf(prefs.currentZone) }
    var statusText by remember { mutableStateOf(prefs.heartbeatStatus) }
    var normalPin by remember { mutableStateOf(prefs.normalPin) }
    var duressPin by remember { mutableStateOf(prefs.duressPin) }
    var alertStage by remember { mutableStateOf(prefs.alertStage) }
    var alertStatus by remember { mutableStateOf(prefs.alertStatus) }
    var safePin by remember { mutableStateOf("") }
    var riskText by remember { mutableStateOf(prefs.riskStatus) }
    var sensorText by remember { mutableStateOf(prefs.sensorReadout) }
    var micText by remember { mutableStateOf(prefs.micReadout) }
    var serviceRunning by remember { mutableStateOf(TrackerService.running) }
    var mapText by remember { mutableStateOf("") }
    var reportCategory by remember { mutableStateOf("Dark street / broken light") }
    var reportNote by remember { mutableStateOf("") }
    var presses by remember { mutableStateOf(prefs.powerPresses.toString()) }

    // If protection was ON but Android stopped the service (e.g. after reinstall), start it again.
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (prefs.protecting && !TrackerService.running && granted) startProtection(context)
        ZoneMap.load(context)
    }

    // Refresh the status line every second.
    LaunchedEffect(Unit) {
        while (true) {
            sensorText = prefs.sensorReadout
            micText = prefs.micReadout
            serviceRunning = TrackerService.running
            mapText = "Zone map: ${ZoneMap.streetCount} streets · ${ZoneMap.bandName()} band"
            zoneText = prefs.currentZone
            statusText = prefs.heartbeatStatus
            protecting = prefs.protecting
            alertStage = prefs.alertStage
            alertStatus = prefs.alertStatus
            riskText = prefs.riskStatus
            delay(1000)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val location = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (location) {
            startProtection(context)
            protecting = true
        } else {
            Toast.makeText(context, "Location permission is needed for protection", Toast.LENGTH_LONG).show()
        }
    }

    Column(
        modifier = Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("TrackHER", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(if (protecting) "Protection ON" else "Protection OFF",
            style = MaterialTheme.typography.titleMedium)
        Text("Current zone: $zoneText")
        Text(statusText, style = MaterialTheme.typography.bodySmall)
        Text(riskText, style = MaterialTheme.typography.bodySmall)
        Text(sensorText, style = MaterialTheme.typography.bodySmall)
        Text(micText, style = MaterialTheme.typography.bodySmall)
        Text(if (serviceRunning) "Background protection: RUNNING" else "Background protection: NOT running",
            color = if (serviceRunning) androidx.compose.ui.graphics.Color(0xFF16A34A)
                    else androidx.compose.ui.graphics.Color(0xFFDC2626),
            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        Text(mapText, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = {
            val url = prefs.serverUrl
            Thread {
                val ok = ZoneMap.update(context, url)
                (context as? android.app.Activity)?.runOnUiThread {
                    Toast.makeText(context,
                        if (ok) "Zone map downloaded: ${ZoneMap.streetCount} streets" else "Download failed: check server / adb reverse",
                        Toast.LENGTH_LONG).show()
                }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) { Text("Download zone map now") }

        // ----- active alert: she can cancel with her PIN -----
        if (alertStage > 0) {
            Text(if (alertStage >= 2) "ALERT ACTIVE · Stage 2" else "ALERT ACTIVE · Stage 1",
                color = androidx.compose.ui.graphics.Color(0xFFDC2626), fontWeight = FontWeight.Bold)
            Text(alertStatus, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = safePin, onValueChange = { safePin = it.filter(Char::isDigit) },
                label = { Text("I'm safe: enter PIN") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                val normal = prefs.normalPin.ifBlank { "1234" }
                val duress = prefs.duressPin.ifBlank { "9999" }
                when (safePin) {
                    normal -> { AlertManager.imSafe(context); Toast.makeText(context, "Cancelled", Toast.LENGTH_SHORT).show() }
                    duress -> { AlertManager.raiseStage2(context, "duress"); Toast.makeText(context, "Cancelled", Toast.LENGTH_SHORT).show() }
                    else -> Toast.makeText(context, "Wrong PIN", Toast.LENGTH_SHORT).show()
                }
                safePin = ""
            }) { Text("I'm safe") }
        } else if (alertStatus.isNotEmpty()) {
            Text(alertStatus, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = name, onValueChange = { name = it },
            label = { Text("Your name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = contacts, onValueChange = { contacts = it },
            label = { Text("Trusted contacts (+91..., comma separated)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = server, onValueChange = { server = it },
            label = { Text("Server address") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = normalPin, onValueChange = { normalPin = it.filter(Char::isDigit).take(6) },
            label = { Text("Normal PIN (cancels)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = duressPin, onValueChange = { duressPin = it.filter(Char::isDigit).take(6) },
            label = { Text("Duress PIN (looks like cancel, sends silent alert)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = presses, onValueChange = { presses = it.filter(Char::isDigit).take(1) },
            label = { Text("Power-button presses for silent alert (3-8)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            if (normalPin.length < 4 || duressPin.length < 4 || normalPin == duressPin) {
                Toast.makeText(context, "PINs must be 4-6 digits and different", Toast.LENGTH_LONG).show()
            } else {
                prefs.name = name; prefs.contacts = contacts; prefs.serverUrl = server
                prefs.normalPin = normalPin; prefs.duressPin = duressPin
                prefs.powerPresses = presses.toIntOrNull() ?: 4
                presses = prefs.powerPresses.toString()
                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
            }
        }) { Text("Save") }

        Spacer(Modifier.height(8.dp))
        // ----- Demo: simulate walking into a real street of each zone -----
        Text("Demo: simulate location (real streets from the map)", fontWeight = FontWeight.Bold)
        Text(if (prefs.simulating) "SIMULATING: ${prefs.simLabel}" else "Using real GPS",
            style = MaterialTheme.typography.bodySmall)
        listOf(Zone.SECURE, Zone.CAUTION, Zone.HIGH_RISK).forEach { z ->
            OutlinedButton(onClick = {
                val p = ZoneMap.pickStreet(z, prefs.lastLat, prefs.lastLon)
                if (p == null) {
                    Toast.makeText(context, "No ${z.label} street in the loaded map for this time band", Toast.LENGTH_LONG).show()
                } else {
                    prefs.zoneOverride = "auto"; override = "auto"
                    prefs.simLat = p.first.toString(); prefs.simLon = p.second.toString()
                    prefs.simLabel = "walking in a ${z.label} street (${ZoneMap.bandName()})"
                    Toast.makeText(context, "Simulating: ${z.label} street", Toast.LENGTH_SHORT).show()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Walk into a ${z.label} street") }
        }
        OutlinedButton(onClick = {
            prefs.simLat = ""; prefs.simLon = ""; prefs.simLabel = ""
            Toast.makeText(context, "Back to real GPS", Toast.LENGTH_SHORT).show()
        }, modifier = Modifier.fillMaxWidth()) { Text("Stop simulating (real GPS)") }

        Spacer(Modifier.height(8.dp))
        Text("Demo: zone override", fontWeight = FontWeight.Bold)
        val options = listOf("auto" to "Auto (real location)") +
            listOf(Zone.SECURE, Zone.CAUTION, Zone.HIGH_RISK).map { it.key to it.label }
        options.forEach { (key, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = override == key, onClick = {
                    override = key
                    prefs.zoneOverride = key
                })
                Text(label)
            }
        }

        // ----- Report a street problem (T28) -----
        Spacer(Modifier.height(8.dp))
        Text("Report a street problem (anonymous)", fontWeight = FontWeight.Bold)
        listOf("Dark street / broken light", "Isolated / no people around", "Blocked view / bushes / walls",
            "Broken or missing footpath", "Harassment hotspot", "Other").forEach { cat ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = reportCategory == cat, onClick = { reportCategory = cat })
                Text(cat)
            }
        }
        OutlinedTextField(value = reportNote, onValueChange = { reportNote = it.take(300) },
            label = { Text("Short note (optional)") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            val lat = prefs.lastLat; val lon = prefs.lastLon
            if (lat == null || lon == null) {
                Toast.makeText(context, "Location not known yet: start protection first", Toast.LENGTH_LONG).show()
            } else {
                val body = org.json.JSONObject().put("lat", lat).put("lon", lon)
                    .put("category", reportCategory).put("note", reportNote).toString()
                val url = prefs.serverUrl + "/api/reports"
                Thread {
                    val ticket = try {
                        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        conn.requestMethod = "POST"; conn.doOutput = true
                        conn.connectTimeout = 5000; conn.readTimeout = 5000
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.outputStream.use { it.write(body.toByteArray()) }
                        val reply = conn.inputStream.bufferedReader().use { it.readText() }
                        conn.disconnect()
                        org.json.JSONObject(reply).optString("ticket", "")
                    } catch (e: Exception) { "" }
                    if (ticket.isEmpty()) AlertManager.queueForLater(context, "/api/reports", body)
                    (context as? android.app.Activity)?.runOnUiThread {
                        Toast.makeText(context,
                            if (ticket.isNotEmpty()) "Report sent: ticket $ticket" else "No connection: saved, will send later",
                            Toast.LENGTH_LONG).show()
                    }
                }.start()
                reportNote = ""
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Send report") }

        Spacer(Modifier.height(8.dp))
        Text("Demo triggers", fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = {
            val lat = prefs.lastLat; val lon = prefs.lastLon
            if (lat != null && lon != null) RatingPrompt.show(context, lat, lon)
        }, modifier = Modifier.fillMaxWidth()) { Text("Demo: ask \"How safe did that street feel?\"") }
        OutlinedButton(onClick = { AlertManager.requestCheckIn(context, "no_reply") },
            modifier = Modifier.fillMaxWidth()) { Text("Demo: Risk 40-69 → \"Are you OK?\"") }
        OutlinedButton(onClick = { AlertManager.raiseStage2(context, "high_risk_points") },
            modifier = Modifier.fillMaxWidth()) { Text("Demo: Risk 70+ → silent Stage 2") }
        Button(onClick = { AlertManager.raiseStage2(context, "manual_sos") },
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = androidx.compose.ui.graphics.Color(0xFFDC2626)),
            modifier = Modifier.fillMaxWidth()) { Text("SOS (silent)") }
        OutlinedButton(onClick = {
            AlertManager.resetForDemo(context)
            Toast.makeText(context, "Alert state reset", Toast.LENGTH_SHORT).show()
        }, modifier = Modifier.fillMaxWidth()) { Text("Demo: reset alert state") }

        Spacer(Modifier.height(8.dp))
        if (!protecting) {
            Button(onClick = {
                prefs.name = name; prefs.contacts = contacts; prefs.serverUrl = server
                val perms = mutableListOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
                perms += Manifest.permission.SEND_SMS
                perms += Manifest.permission.RECORD_AUDIO
                if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
                permissionLauncher.launch(perms.toTypedArray())
            }, modifier = Modifier.fillMaxWidth()) { Text("Start protection") }
        } else {
            OutlinedButton(onClick = {
                stopProtection(context)
                protecting = false
            }, modifier = Modifier.fillMaxWidth()) { Text("Stop protection") }
        }
    }
}
