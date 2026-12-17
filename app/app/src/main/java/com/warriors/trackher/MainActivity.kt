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

    // Refresh the status line every second.
    LaunchedEffect(Unit) {
        while (true) {
            zoneText = prefs.currentZone
            statusText = prefs.heartbeatStatus
            protecting = prefs.protecting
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

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = name, onValueChange = { name = it },
            label = { Text("Your name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = contacts, onValueChange = { contacts = it },
            label = { Text("Trusted contacts (+91..., comma separated)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = server, onValueChange = { server = it },
            label = { Text("Server address") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            prefs.name = name; prefs.contacts = contacts; prefs.serverUrl = server
            Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
        }) { Text("Save") }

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

        Spacer(Modifier.height(8.dp))
        if (!protecting) {
            Button(onClick = {
                prefs.name = name; prefs.contacts = contacts; prefs.serverUrl = server
                val perms = mutableListOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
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
