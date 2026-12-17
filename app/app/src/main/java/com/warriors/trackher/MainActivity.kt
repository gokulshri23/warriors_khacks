package com.warriors.trackher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- colours (from the team's UI design) ----------
private val Navy = Color(0xFF0B2545)
private val Teal = Color(0xFF0F766E)
private val Green = Color(0xFF16A34A)
private val Amber = Color(0xFFF59E0B)
private val Red = Color(0xFFDC2626)
private val Blue = Color(0xFF2563EB)
private val Grey = Color(0xFF94A3B8)
private val Bg = Color(0xFFF5F7FA)
private val Line = Color(0xFFE2E8F0)
private val Ink = Color(0xFF0F172A)
private val Muted = Color(0xFF64748B)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName   // map tiles: identify the app
        Net.token = Prefs(this).token
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal, background = Bg, surface = Color.White)) {
                Column(Modifier.fillMaxSize().background(Navy)) {
                    Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars))
                    Surface(modifier = Modifier.fillMaxWidth().weight(1f), color = Bg) { TrackHerApp() }
                    Spacer(Modifier.fillMaxWidth().background(Color.White).windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
            }
        }
    }
}

// ---------- helpers ----------

private fun startProtection(context: Context) =
    ContextCompat.startForegroundService(context, Intent(context, TrackerService::class.java))

private fun stopProtection(context: Context) {
    Prefs(context).protecting = false
    context.stopService(Intent(context, TrackerService::class.java))
}

private fun zoneColor(key: String) = when (key) {
    "secure" -> Green
    "caution", "unverified" -> Amber
    "high_risk" -> Red
    "saved_place" -> Blue
    else -> Grey
}

private fun zoneWords(key: String) = when (key) {
    "secure" -> "High safety"
    "caution" -> "Moderate safety"
    "unverified" -> "Not enough data"
    "high_risk" -> "Low safety · stay alert"
    "saved_place" -> "Saved place"
    else -> "Zone not known yet"
}

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
private fun clock(ms: Long) = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(ms))

/** Silent alerts (duress PIN, power button, automatic 70+) never show on her screen. */
private val COVERT_ALERTS = setOf("duress", "power_button", "high_risk_points")

private val ISSUE_TYPES = listOf("Poor street lighting", "Damaged footpath", "Road obstruction",
    "Isolated / no people around", "Blocked view / bushes / walls", "Harassment hotspot", "Other")

/** POST JSON on a background thread; result (code, reply) delivered on the UI thread. */
private fun postJson(ctx: Context, url: String, body: JSONObject, auth: Boolean = true,
                     done: (Int, JSONObject) -> Unit) {
    Thread {
        var code = 0
        var reply = JSONObject()
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 6000; conn.readTimeout = 20000
            conn.setRequestProperty("Content-Type", "application/json")
            if (auth) Net.auth(conn)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            code = conn.responseCode
            val text = (if (code == 200) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
            reply = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            conn.disconnect()
        } catch (e: Exception) {
            reply = JSONObject().put("detail", "Cannot reach the server: check the cable link and server address")
        }
        (ctx as Activity).runOnUiThread { done(code, reply) }
    }.start()
}

private fun getJsonArray(ctx: Context, url: String, done: (JSONArray?) -> Unit) {
    Thread {
        val arr = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000; conn.readTimeout = 15000
            Net.auth(conn)
            val t = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect(); JSONArray(t)
        } catch (e: Exception) { null }
        (ctx as Activity).runOnUiThread { done(arr) }
    }.start()
}

/** Shrink a photo and turn it into text for upload (max 900 px, JPEG 70%). */
private fun photoToBase64(b: Bitmap): String {
    val scale = minOf(1f, 900f / maxOf(b.width, b.height))
    val small = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 70, out)
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

private fun loadBitmap(ctx: Context, uri: Uri): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1800) sample *= 2
    ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
} catch (e: Exception) { null }

// ---------- building blocks ----------

@Composable
private fun Card(modifier: Modifier = Modifier, padding: Int = 16, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White)
        .border(1.dp, Line, RoundedCornerShape(14.dp)).padding(padding.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun Small(text: String, color: Color = Muted) = Text(text, color = color, fontSize = 12.sp)

@Composable
private fun PrimaryButton(text: String, color: Color = Green, icon: ImageVector? = null, onClick: () -> Unit) {
    Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = color),
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(52.dp)) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

@Composable
private fun TopBar(title: String, onBack: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().background(Navy).padding(horizontal = 12.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            Icon(AppIcons.Back, "Back", tint = Color.White, modifier = Modifier.size(26.dp).clickable(onClick = onBack))
            Spacer(Modifier.width(12.dp))
        } else Spacer(Modifier.width(8.dp))
        Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Avatar(name: String, size: Int = 52) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0xFFCCFBF1)), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase().ifBlank { "T" }, color = Teal, fontWeight = FontWeight.Bold,
            fontSize = (size / 2.3).sp)
    }
}

@Composable
private fun IconTile(icon: ImageVector, tint: Color, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(14.dp))
        .clickable(onClick = onClick).padding(vertical = 18.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(28.dp))
        Text(label, fontWeight = FontWeight.SemiBold, color = Ink, fontSize = 14.sp)
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, color: Color = Ink, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 13.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (color == Ink) Navy else color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, color = color, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Icon(AppIcons.Chevron, null, tint = Grey, modifier = Modifier.size(20.dp))
    }
}

/** Real OpenStreetMap map: zone-coloured streets, her position, routes, destination, tap to pick. */
@Composable
private fun TrackMap(
    modifier: Modifier, myLat: Double?, myLon: Double?, showStreets: Boolean,
    routes: List<Pair<List<Pair<Double, Double>>, Color>>, dest: Pair<Double, Double>?,
    drawKey: String, onTap: ((Double, Double) -> Unit)? = null
) {
    val ctx = LocalContext.current
    val map = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            clipToOutline = true
            controller.setZoom(16.0)
            controller.setCenter(GeoPoint(myLat ?: 13.0108, myLon ?: 80.2354))
        }
    }
    val me = remember { Marker(map).apply { setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = "You" } }
    val drawn = remember { arrayOf("", if (myLat != null) "centred" else "") }   // plain holder, not Compose state
    DisposableEffect(Unit) { map.onResume(); onDispose { map.onPause(); map.onDetach() } }

    AndroidView(factory = { map }, modifier = modifier.clipToBounds()) { m ->
        if (drawKey != drawn[0]) {
            drawn[0] = drawKey
            m.overlays.clear()
            if (onTap != null) m.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean { p?.let { onTap(it.latitude, it.longitude) }; return true }
                override fun longPressHelper(p: GeoPoint?) = false
            }))
            if (showStreets) {
                val band = ZoneMap.currentBand()
                for (s in ZoneMap.all()) m.overlays.add(Polyline().apply {
                    setPoints(s.lat.indices.map { GeoPoint(s.lat[it], s.lon[it]) })
                    outlinePaint.color = zoneColor(s.zones[band]).copy(alpha = 0.55f).toArgb()
                    outlinePaint.strokeWidth = 8f
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                })
            }
            for ((pts, color) in routes) m.overlays.add(Polyline().apply {
                setPoints(pts.map { GeoPoint(it.first, it.second) })
                outlinePaint.color = color.toArgb()
                outlinePaint.strokeWidth = 15f
                outlinePaint.strokeCap = Paint.Cap.ROUND
            })
            dest?.let { m.overlays.add(Marker(m).apply {
                position = GeoPoint(it.first, it.second); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = "Destination"
            }) }
            m.overlays.add(me)
        }
        if (myLat != null && myLon != null) {
            me.position = GeoPoint(myLat, myLon)
            if (drawn[1] != "centred") { m.controller.setCenter(me.position); drawn[1] = "centred" }
        }
        m.invalidate()
    }
}

// ================= APP =================

@Composable
fun TrackHerApp() {
    val context = LocalContext.current
    var loggedIn by remember { mutableStateOf(Prefs(context).token.isNotEmpty()) }
    if (!loggedIn) LoginScreen(onLoggedIn = { loggedIn = true })
    else MainTabs(onLogout = { loggedIn = false })
}

// ---------- LOGIN: phone + one-time SMS code ----------

@Composable
private fun LoginScreen(onLoggedIn: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var name by remember { mutableStateOf(p.name) }
    var phone by remember { mutableStateOf(p.phone) }
    var server by remember { mutableStateOf(p.serverUrl) }
    var otp by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val base = server.trim().trimEnd('/')

    Column(Modifier.fillMaxSize().background(Color.White).verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(36.dp))
        Icon(Logo.Mark, "TrackHER", tint = Color.Unspecified, modifier = Modifier.size(84.dp))
        Row {
            Text("Track", color = Navy, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text("HER", color = Teal, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        Text("Safe journey. Stronger city.", color = Muted, fontSize = 15.sp)
        Spacer(Modifier.height(12.dp))
        if (!sent) {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Your name") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = phone, onValueChange = { phone = it.filter { c -> c.isDigit() || c == '+' }.take(13) },
                label = { Text("Mobile number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            PrimaryButton(if (busy) "Sending…" else "Send login code", Teal) {
                if (busy || name.isBlank() || phone.length < 10) return@PrimaryButton
                busy = true; msg = ""
                postJson(ctx, "$base/api/app/request_otp", JSONObject().put("phone", phone), auth = false) { c, r ->
                    busy = false
                    if (c == 200) { sent = true; phone = r.optString("phone", phone); msg = r.optString("note") }
                    else msg = r.optString("detail", "Could not send the code")
                }
            }
        } else {
            Text("Enter the 6-digit code sent to $phone", color = Ink, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = otp, onValueChange = { otp = it.filter(Char::isDigit).take(6) },
                label = { Text("Login code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            PrimaryButton(if (busy) "Checking…" else "Verify and continue", Green) {
                if (busy || otp.length != 6) return@PrimaryButton
                busy = true; msg = ""
                postJson(ctx, "$base/api/app/verify_otp",
                    JSONObject().put("phone", phone).put("code", otp).put("name", name), auth = false) { c, r ->
                    busy = false
                    if (c == 200) {
                        p.token = r.getString("token"); p.setUserId(r.getString("user_id"))
                        p.phone = r.optString("phone", phone); p.name = name.trim(); p.serverUrl = base
                        Net.token = p.token
                        onLoggedIn()
                    } else msg = r.optString("detail", "Wrong code")
                }
            }
            OutlinedButton(onClick = { sent = false; otp = "" }, modifier = Modifier.fillMaxWidth()) { Text("Change number / resend") }
        }
        if (msg.isNotEmpty()) Small(msg, if (msg.startsWith("Code") || msg.startsWith("SMS")) Muted else Red)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = server, onValueChange = { server = it }, label = { Text("Server address") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Small("Your number is used only to log in and to alert your trusted contacts.")
    }
}

// ---------- tabs ----------

@Composable
private fun MainTabs(onLogout: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var tab by remember { mutableIntStateOf(0) }
    var screen by remember { mutableStateOf("") }          // sub-screen on top of the tabs
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (prefs.protecting && !TrackerService.running && granted) startProtection(context)
        ZoneMap.load(context)
        if (ZoneMap.streetCount == 0) Thread { ZoneMap.update(context, prefs.serverUrl) }.start()
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000); tick++
            if (prefs.showSafe) { prefs.showSafe = false; screen = "safe" }   // arrived → "You're safe"
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
            startProtection(context) else toast(context, "Location permission is needed for protection")
    }
    val startProtect = {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.SEND_SMS, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        launcher.launch(perms.toTypedArray())
    }
    val go: (String) -> Unit = { screen = it }
    BackHandler(enabled = screen.isNotEmpty()) { screen = "" }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                screen == "safe" -> SafeScreen(onHome = { screen = ""; tab = 0 })
                screen == "report" -> ReportScreen(onBack = { screen = "" }, onSent = { id -> screen = "status:$id" })
                screen.startsWith("status:") -> StatusScreen(screen.removePrefix("status:").toIntOrNull() ?: 0,
                    onBack = { screen = "" })
                screen.startsWith("profile:") -> ProfileDetail(screen.removePrefix("profile:"), tick, startProtect,
                    go, onBack = { screen = "" })
                tab == 0 -> HomeScreen(tick, startProtect, onJourney = { tab = 1 }, onReport = { screen = "report" },
                    onMap = { tab = 1 }, onSafe = { screen = "safe" })
                tab == 1 -> JourneyTab(tick)
                tab == 2 -> ReportsTab(tick, onNew = { screen = "report" }, onOpen = { screen = "status:$it" })
                else -> ProfileTab(go, onLogout)
            }
        }
        if (screen.isEmpty()) NavigationBar(containerColor = Color.White) {
            listOf(AppIcons.Home to "Home", AppIcons.Route to "Journey", AppIcons.List to "Reports",
                AppIcons.Person to "Profile").forEachIndexed { i, (icon, label) ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, label) },
                    label = { Text(label) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Green, selectedTextColor = Green,
                        indicatorColor = Color(0xFFDCFCE7)))
            }
        }
    }
}

// ---------- HOME (mockup screen 1) ----------

@Composable
private fun HomeScreen(tick: Int, startProtect: () -> Unit, onJourney: () -> Unit, onReport: () -> Unit,
                       onMap: () -> Unit, onSafe: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    @Suppress("UNUSED_VARIABLE") val t = tick
    var safePin by remember { mutableStateOf("") }
    val zoneKey = p.currentZoneKey
    val visibleAlert = p.alertStage > 0 && p.alertType !in COVERT_ALERTS
    val history = remember(tick / 5) { try { JSONArray(p.journeyHistory) } catch (e: Exception) { JSONArray() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // navy header with greeting + avatar
        Box(Modifier.fillMaxWidth().height(150.dp).background(Navy)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Hello, ${p.name.ifBlank { "there" }}!", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Stay safe, stay confident.", color = Color(0xFFCBD5E1), fontSize = 14.sp)
                }
                Avatar(p.name, 50)
            }
        }
        Column(Modifier.offset(y = (-46).dp).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Street Safety Score card
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) {
                        Icon(AppIcons.Shield, null, tint = zoneColor(zoneKey), modifier = Modifier.size(58.dp))
                        Icon(AppIcons.CheckCircle, null, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Street Safety Score", color = Ink, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(if (p.streetScore >= 0) "${p.streetScore}" else "--", fontSize = 36.sp,
                                fontWeight = FontWeight.Bold, color = Ink)
                            Text(" / 100", color = Muted, fontSize = 15.sp, modifier = Modifier.padding(bottom = 7.dp))
                        }
                        Text(zoneWords(zoneKey), color = zoneColor(zoneKey), fontWeight = FontWeight.SemiBold)
                        Small("${p.streetName.ifBlank { "Not on a mapped street" }} · ${ZoneMap.bandName()}")
                    }
                }
            }
            if (visibleAlert) Card {
                Text(if (p.alertStage >= 2) "Alert active · Stage 2" else "Alert active · Stage 1", color = Red,
                    fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Small(p.alertStatus)
                OutlinedTextField(value = safePin, onValueChange = { safePin = it.filter(Char::isDigit) },
                    label = { Text("I'm safe: enter PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    when (safePin) {
                        p.normalPin.ifBlank { "1234" } -> { AlertManager.imSafe(ctx); toast(ctx, "Cancelled") }
                        p.duressPin.ifBlank { "9999" } -> { AlertManager.raiseStage2(ctx, "duress"); toast(ctx, "Cancelled") }
                        else -> toast(ctx, "Wrong PIN")
                    }
                    safePin = ""
                }, modifier = Modifier.fillMaxWidth()) { Text("I'm safe") }
            }
            if (!TrackerService.running) PrimaryButton("Turn on protection", Teal, AppIcons.Shield, startProtect)
            if (p.journeyActive) PrimaryButton("Continue journey to ${p.journeyDest}", Green, AppIcons.Route, onJourney)
            else PrimaryButton("Start Safe Journey  →", Green, null, onJourney)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(AppIcons.Warning, Red, "Report Unsafe Street", Modifier.weight(1f), onReport)
                IconTile(AppIcons.Place, Blue, "View Map", Modifier.weight(1f), onMap)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent Journeys", fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp, modifier = Modifier.weight(1f))
                if (p.lastTrip.isNotEmpty()) Text("Last summary", color = Teal, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onSafe))
            }
            if (history.length() == 0) Small("Your completed safe journeys will appear here.")
            for (i in 0 until minOf(history.length(), 3)) TripRow(history.getJSONObject(i))
            Button(onClick = { AlertManager.raiseStage2(ctx, "manual_sos"); toast(ctx, "Sent") },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFEE2E2)),
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Icon(AppIcons.Warning, null, tint = Red); Spacer(Modifier.width(8.dp))
                Text("SOS · silent alert", color = Red, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Small(if (TrackerService.running) "Protection running in the background" else "Protection is off",
                if (TrackerService.running) Green else Red)
        }
    }
}

@Composable
private fun TripRow(t: JSONObject) {
    Card(padding = 12) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.CheckCircle, null, tint = if (t.optBoolean("arrived")) Green else Grey)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("To ${t.optString("dest")}", color = Ink, fontWeight = FontWeight.SemiBold)
                Small("${t.optInt("minutes")} min · ${t.optString("kind")} route" +
                    (if (t.optInt("score", -1) >= 0) " · score ${t.optInt("score")}" else ""))
            }
            Small(clock(t.optLong("ts")))
        }
    }
}

// ---------- JOURNEY tab: plan (screen 2) or on journey (screen 3) ----------

@Composable
private fun JourneyTab(tick: Int) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    @Suppress("UNUSED_VARIABLE") val t = tick
    if (p.journeyActive) OnJourneyScreen(tick) else PlanJourneyScreen(tick)
}

@Composable
private fun PlanJourneyScreen(tick: Int) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    @Suppress("UNUSED_VARIABLE") val t = tick
    var dest by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var destName by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var routes by remember { mutableStateOf<JourneyManager.Routes?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var choice by remember { mutableStateOf("safer") }
    val lat = p.lastLat; val lon = p.lastLon
    val matches = remember(query) {
        if (query.length < 2) emptyList()
        else ZoneMap.all().filter { it.name.contains(query, ignoreCase = true) && !it.name.startsWith("Unnamed") }
            .distinctBy { it.name }.take(5)
    }

    fun pick(a: Double, b: Double, name: String) {
        dest = Pair(a, b); destName = name; routes = null; error = ""; query = ""
        if (lat == null || lon == null) { error = "Waiting for your location (turn on protection)"; return }
        loading = true
        Thread {
            try {
                val res = JourneyManager.fetchRoutes(p.serverUrl, lat, lon, a, b)
                (ctx as Activity).runOnUiThread { routes = res; loading = false }
            } catch (e: Exception) {
                (ctx as Activity).runOnUiThread { error = e.message ?: "No route found"; loading = false }
            }
        }.start()
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Plan Your Journey")
        Column(Modifier.background(Navy).padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Place, null, tint = Blue, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                    Column { Small("From"); Text(p.streetName.ifBlank { "Your location" }, color = Ink, fontWeight = FontWeight.SemiBold) }
                }
                HorizontalDivider(color = Line)
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Search, null, tint = Red, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                    OutlinedTextField(value = if (query.isEmpty() && destName.isNotEmpty()) destName else query,
                        onValueChange = { query = it; destName = "" }, singleLine = true,
                        label = { Text("To: search a street or tap the map") }, modifier = Modifier.fillMaxWidth())
                }
                matches.forEach { s ->
                    Text(s.name, color = Ink, modifier = Modifier.fillMaxWidth().clickable {
                        val m = s.lat.size / 2; pick(s.lat[m], s.lon[m], s.name)
                    }.padding(horizontal = 44.dp, vertical = 10.dp))
                }
            }
        }
        val r = routes
        val lines = if (r == null) emptyList() else listOf(
            r.fastest.coords to (if (choice == "fastest") Blue else Blue.copy(alpha = 0.45f)),
            r.safer.coords to (if (choice == "safer") Green else Green.copy(alpha = 0.45f)))
        TrackMap(Modifier.fillMaxWidth().weight(1f), lat, lon, showStreets = true, routes = lines, dest = dest,
            drawKey = "plan-$dest-${r?.hashCode()}-$choice-${ZoneMap.streetCount}",
            onTap = { a, b -> pick(a, b, ZoneMap.streetAt(a, b)?.first ?: "Selected place") })
        Column(Modifier.background(Color.White).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                loading -> Small("Finding the fastest and the safer route…", Ink)
                error.isNotEmpty() -> Small(error, Red)
                r == null -> Small("Search a street above, or tap your destination on the map.", Ink)
            }
            if (r != null && r.safer.lengthM < 40) {
                Small("You're already at this place. Pick a destination further away.", Ink)
            } else if (r != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RouteCard("Fastest Route", r.fastest, choice == "fastest", Blue, Modifier.weight(1f)) { choice = "fastest" }
                    RouteCard("Safer Route", r.safer, choice == "safer", Green, Modifier.weight(1f)) { choice = "safer" }
                }
                if (r.gapM > 0) Small("Note: the last ${r.gapM} m to your destination are not on mapped streets.", Amber)
                Small(if (r.same) "Both are the same route: it is already the safest way."
                      else "Why this route? The safer route avoids High-Risk streets for the ${r.band} time band (estimated from OpenStreetMap).")
                PrimaryButton(if (choice == "safer") "Choose Safer Route" else "Choose Fastest Route", Green) {
                    val d = dest ?: return@PrimaryButton
                    val opt = if (choice == "safer") r.safer else r.fastest
                    JourneyManager.start(ctx, destName.ifBlank { "your destination" }, d.first, d.second, opt,
                        if (choice == "safer") "Safe" else "Fastest")
                    toast(ctx, "Journey started")
                }
            }
        }
    }
}

@Composable
private fun RouteCard(title: String, o: JourneyManager.RouteOption, selected: Boolean, color: Color,
                      modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp))
        .border(if (selected) 2.dp else 1.dp, if (selected) color else Line, RoundedCornerShape(14.dp))
        .background(if (selected) color.copy(alpha = 0.06f) else Color.White)
        .clickable(onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontWeight = FontWeight.SemiBold, color = color)
            if (selected) { Spacer(Modifier.width(4.dp)); Icon(AppIcons.CheckCircle, null, tint = color, modifier = Modifier.size(16.dp)) }
        }
        Text("${o.minutes} min", fontWeight = FontWeight.Bold, color = Ink, fontSize = 18.sp)
        Small("${"%.1f".format(o.lengthM / 1000.0)} km · score ${o.avgScore}")
        Small("High-Risk ${o.highRiskPct}%", if (o.highRiskPct > 0) Red else Green)
    }
}

@Composable
private fun OnJourneyScreen(tick: Int) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    @Suppress("UNUSED_VARIABLE") val t = tick
    val left = ((p.journeyEta - System.currentTimeMillis()) / 60_000).toInt()
    val dest = p.journeyDestLat.toDoubleOrNull()?.let { a -> p.journeyDestLon.toDoubleOrNull()?.let { b -> Pair(a, b) } }
    val contact = p.contacts.split(",").firstOrNull { it.isNotBlank() }?.trim()
    val checkAt = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(p.journeyEta + 10 * 60_000L))

    Column(Modifier.fillMaxSize()) {
        TopBar("On Your Journey")
        Box(Modifier.fillMaxWidth().weight(1f)) {
            TrackMap(Modifier.fillMaxSize(), p.lastLat, p.lastLon, showStreets = false,
                routes = listOf(JourneyManager.routeCoords(ctx) to Green), dest = dest, drawKey = "journey-${p.journeyStart}")
            Row(Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(RoundedCornerShape(14.dp))
                .background(Color.White).border(1.dp, Line, RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Clock, null, tint = Teal); Spacer(Modifier.width(10.dp))
                Column {
                    Small("Estimated time")
                    Text(if (left >= 0) "$left min" else "${-left} min late", fontWeight = FontWeight.Bold,
                        color = if (left >= 0) Ink else Red, fontSize = 18.sp)
                }
            }
        }
        Column(Modifier.background(Color.White).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Small("To ${p.journeyDest} · ${p.journeyInfo}", Ink)
            Card(padding = 12) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar("C", 40); Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Small("Trusted contact"); Text(contact ?: "Add one in Profile", color = Ink, fontWeight = FontWeight.SemiBold)
                    }
                    if (contact != null) OutlinedButton(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$contact"))
                            .putExtra("sms_body", "I'm on my way to ${p.journeyDest} with TrackHER."))
                    }) { Text("Message") }
                }
            }
            Card(padding = 12) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Bell, null, tint = Blue); Spacer(Modifier.width(10.dp))
                    Column { Text("Check-in reminder", color = Ink, fontWeight = FontWeight.SemiBold)
                        Small("If you have not arrived by $checkAt or leave the route, we ask \"Are you OK?\"") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { JourneyManager.end(ctx, arrived = true) }, shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Green), modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("I've arrived", fontWeight = FontWeight.SemiBold) }
                Button(onClick = { JourneyManager.end(ctx, arrived = false) }, shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Red), modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("End Journey", fontWeight = FontWeight.SemiBold) }
            }
            Button(onClick = { AlertManager.raiseStage2(ctx, "manual_sos"); toast(ctx, "Help is on the way") },
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFEE2E2)),
                modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Icon(AppIcons.Warning, null, tint = Red); Spacer(Modifier.width(8.dp))
                Text("Help", color = Red, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ---------- YOU'RE SAFE (screen 4) ----------

@Composable
private fun SafeScreen(onHome: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    val trip = remember { try { JSONObject(p.lastTrip) } catch (e: Exception) { JSONObject() } }
    val arrived = trip.optBoolean("arrived", true)
    Column(Modifier.fillMaxSize().background(Color.White).verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Spacer(Modifier.height(40.dp))
        Icon(AppIcons.CheckCircle, null, tint = if (arrived) Green else Grey, modifier = Modifier.size(110.dp))
        Text(if (arrived) "You're Safe!" else "Journey ended", color = Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(if (arrived) "Your trusted contact has been notified." else "No arrival message was sent.",
            color = Muted, fontSize = 15.sp)
        Card {
            Text("Trip Summary", fontWeight = FontWeight.Bold, color = Ink)
            listOf("Destination" to trip.optString("dest", "-"),
                "Distance" to "${"%.1f".format(trip.optDouble("km", 0.0))} km",
                "Time" to "${trip.optInt("minutes")} min",
                "Route" to "${trip.optString("kind", "-")} route",
                "Safety Score" to (if (trip.optInt("score", -1) >= 0) "${trip.optInt("score")} / 100" else "-")).forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(k, color = Muted, modifier = Modifier.weight(1f)); Text(v, color = Ink, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        PrimaryButton("Back to Home", Navy, AppIcons.Home, onHome)
    }
}

// ---------- REPORT AN ISSUE (screen 5) ----------

@Composable
private fun ReportScreen(onBack: () -> Unit, onSent: (Int) -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var type by remember { mutableStateOf(ISSUE_TYPES[0]) }
    var open by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { b -> if (b != null) photo = b }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) photo = loadBitmap(ctx, uri)
    }
    val lat = p.lastLat; val lon = p.lastLon

    Column(Modifier.fillMaxSize()) {
        TopBar("Report an Issue", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFFE2E8F0)),
                contentAlignment = Alignment.Center) {
                val b = photo
                if (b != null) {
                    Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Text("Remove", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopEnd)
                        .padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x99000000))
                        .clickable { photo = null }.padding(horizontal = 10.dp, vertical = 4.dp))
                } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(AppIcons.Image, null, tint = Grey, modifier = Modifier.size(40.dp)); Small("Add a photo of the problem (optional)")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { camera.launch(null) }, modifier = Modifier.weight(1f)) {
                    Icon(AppIcons.Camera, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Camera") }
                OutlinedButton(onClick = { gallery.launch("image/*") }, modifier = Modifier.weight(1f)) {
                    Icon(AppIcons.Image, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Gallery") }
            }
            Text("Issue Type", fontWeight = FontWeight.SemiBold, color = Ink)
            Box {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))
                    .background(Color.White).clickable { open = true }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Warning, null, tint = Amber, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                    Text(type, color = Ink, modifier = Modifier.weight(1f)); Icon(AppIcons.ArrowDown, null, tint = Grey)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    ISSUE_TYPES.forEach { t -> DropdownMenuItem(text = { Text(t) }, onClick = { type = t; open = false }) }
                }
            }
            Text("Location", fontWeight = FontWeight.SemiBold, color = Ink)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))
                .background(Color.White).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Place, null, tint = Red, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                Text(if (lat == null) "Location not known yet (turn on protection)" else p.streetName.ifBlank { "Your current position" },
                    color = Ink)
            }
            Text("Description (optional)", fontWeight = FontWeight.SemiBold, color = Ink)
            OutlinedTextField(value = note, onValueChange = { note = it.take(300) }, placeholder = { Text("e.g. Street light not working") },
                modifier = Modifier.fillMaxWidth().height(110.dp))
            Small("Reports are anonymous. Your name and number are not shared with the city.")
        }
        Column(Modifier.background(Color.White).padding(16.dp)) {
            PrimaryButton(if (busy) "Submitting…" else "Submit Report", Green) {
                if (busy) return@PrimaryButton
                if (lat == null || lon == null) { toast(ctx, "Location not known yet"); return@PrimaryButton }
                busy = true
                val body = JSONObject().put("lat", lat).put("lon", lon).put("category", type).put("note", note)
                photo?.let { body.put("photo", photoToBase64(it)) }
                postJson(ctx, p.serverUrl + "/api/reports", body) { c, r ->
                    busy = false
                    val id = r.optString("ticket").removePrefix("TKT-").toIntOrNull()
                    if (c == 200 && id != null) {
                        p.myTickets = (p.myTickets.split(",").filter { it.isNotBlank() } + id.toString()).joinToString(",")
                        toast(ctx, "Report submitted: ${r.optString("ticket")}")
                        onSent(id)
                    } else if (c == 0) {
                        AlertManager.queueForLater(ctx, "/api/reports", body.toString())
                        toast(ctx, "No connection: saved, will send later"); onBack()
                    } else toast(ctx, r.optString("detail", "Report failed"))
                }
            }
        }
    }
}

// ---------- REPORT STATUS (screen 6) ----------

@Composable
private fun StatusScreen(id: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var ticket by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            getJsonArray(ctx, p.serverUrl + "/api/app/tickets?ids=$id") { a -> if (a != null && a.length() > 0) ticket = a.getJSONObject(0) }
            delay(8000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Report Status", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val tk = ticket
            if (tk == null) {
                Small("Loading TKT-%04d…".format(id))
            } else {
                Text("${tk.optString("ticket")} · ${tk.optString("category")}", color = Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Small("${tk.optString("street_name")} · ${tk.optString("band")}")
                Spacer(Modifier.height(10.dp))
                val events = tk.optJSONArray("events") ?: JSONArray()
                fun whenText(prefix: String): String? {
                    for (i in 0 until events.length()) {
                        val e = events.getJSONObject(i)
                        if (e.optString("text").startsWith(prefix)) return clock((e.optDouble("ts") * 1000).toLong())
                    }
                    return null
                }
                val status = tk.optString("status")
                val order = listOf("submitted", "reviewed", "in_repair", "fixed", "confirmed")
                val idx = if (status == "flagged" || status == "reopened") 0 else order.indexOf(status).coerceAtLeast(0)
                val steps = listOf(
                    Triple("Report Submitted", whenText("Submitted") ?: "", 0),
                    Triple("Under Review", whenText("Reviewed") ?: (if (status == "flagged") "Flagged: 3+ reports on this street" else "By city officers"), 1),
                    Triple("In Progress", whenText("Repair started") ?: "Repair scheduled", 2),
                    Triple("Fixed", whenText("Marked fixed") ?: "Waiting for repair", 3),
                    Triple("Resolved", whenText("Residents confirmed") ?: "Confirmed by residents", 4))
                steps.forEach { (title, sub, i) ->
                    Row(verticalAlignment = Alignment.Top) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(AppIcons.CheckCircle, null, tint = if (i <= idx) Green else Color(0xFFCBD5E1), modifier = Modifier.size(28.dp))
                            if (i < 4) Box(Modifier.width(3.dp).height(34.dp).background(if (i < idx) Green else Line))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(title, color = if (i <= idx) Ink else Muted, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Small(sub)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFFDCFCE7)).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.CheckCircle, null, tint = Green); Spacer(Modifier.width(10.dp))
                    Text("Thank you for helping make your city safer!", color = Color(0xFF166534), fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Column(Modifier.padding(16.dp)) { PrimaryButton("Back to Home", Navy, null, onBack) }
    }
}

// ---------- REPORTS tab ----------

@Composable
private fun ReportsTab(tick: Int, onNew: () -> Unit, onOpen: (Int) -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    var mine by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    LaunchedEffect(tick / 10) {
        val ids = p.myTickets.split(",").mapNotNull { it.trim().toIntOrNull() }
        if (ids.isNotEmpty()) getJsonArray(ctx, p.serverUrl + "/api/app/tickets?ids=" + ids.joinToString(",")) { a ->
            if (a != null) mine = (0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optInt("id") }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("My Reports")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Report an Issue", Green, AppIcons.Warning, onNew)
            if (mine.isEmpty()) Small("Your reports and their repair status appear here.")
            mine.forEach { r ->
                val st = r.optString("status")
                Card(Modifier.clickable { onOpen(r.optInt("id")) }, padding = 12) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${r.optString("ticket")} · ${r.optString("category")}", color = Ink, fontWeight = FontWeight.SemiBold)
                            Small(r.optString("street_name"))
                        }
                        Text(st.replace("_", " ").replaceFirstChar { it.uppercase() }, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            color = when (st) { "confirmed" -> Green; "flagged", "reopened" -> Red; "submitted" -> Blue; else -> Amber })
                        Icon(AppIcons.Chevron, null, tint = Grey)
                    }
                }
            }
        }
    }
}

// ---------- PROFILE (screen 7) ----------

@Composable
private fun ProfileTab(go: (String) -> Unit, onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().height(90.dp).background(Navy))
        Column(Modifier.offset(y = (-48).dp).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.clip(CircleShape).background(Color.White).padding(4.dp)) { Avatar(p.name, 88) }
            Text(p.name.ifBlank { "TrackHER user" }, color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Small(p.phone)
            OutlinedButton(onClick = { go("profile:edit") }) { Text("Edit Profile") }
            Spacer(Modifier.height(6.dp))
            Card(padding = 8) {
                MenuRow(AppIcons.Route, "Journey History") { go("profile:history") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Warning, "Reported Issues") { go("profile:reports") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Phone, "Emergency Contacts") { go("profile:contacts") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Lock, "Safety Settings") { go("profile:safety") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Settings, "App Settings") { go("profile:app") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Info, "About TrackHER") { go("profile:about") }
                HorizontalDivider(color = Line)
                MenuRow(AppIcons.Bug, "Demo Controls (for judges)") { go("profile:demo") }
            }
            Button(onClick = { stopProtection(ctx); p.token = ""; Net.token = ""; onLogout() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFEE2E2)), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Icon(AppIcons.Logout, null, tint = Red); Spacer(Modifier.width(8.dp)); Text("Log Out", color = Red, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ProfileDetail(which: String, tick: Int, startProtect: () -> Unit, go: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { Prefs(ctx) }
    @Suppress("UNUSED_VARIABLE") val t = tick
    val title = mapOf("edit" to "Edit Profile", "history" to "Journey History", "reports" to "Reported Issues",
        "contacts" to "Emergency Contacts", "safety" to "Safety Settings", "app" to "App Settings",
        "about" to "About TrackHER", "demo" to "Demo Controls")[which] ?: "Profile"
    var name by remember { mutableStateOf(p.name) }
    var contacts by remember { mutableStateOf(p.contacts) }
    var normalPin by remember { mutableStateOf(p.normalPin) }
    var duressPin by remember { mutableStateOf(p.duressPin) }
    var presses by remember { mutableStateOf(p.powerPresses.toString()) }
    var server by remember { mutableStateOf(p.serverUrl) }
    var securityPin by remember { mutableStateOf("") }
    var override by remember { mutableStateOf(p.zoneOverride) }

    Column(Modifier.fillMaxSize()) {
        TopBar(title, onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (which) {
                "edit" -> Card {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Your name") }, modifier = Modifier.fillMaxWidth())
                    Small("Mobile number: ${p.phone} (used for login)")
                    PrimaryButton("Save", Teal) { p.name = name.trim(); toast(ctx, "Saved"); onBack() }
                }
                "history" -> {
                    val h = try { JSONArray(p.journeyHistory) } catch (e: Exception) { JSONArray() }
                    if (h.length() == 0) Small("No journeys yet. Start one from Home.")
                    for (i in 0 until h.length()) TripRow(h.getJSONObject(i))
                }
                "reports" -> {
                    Small("Open the Reports tab to see every report and its live status.")
                    PrimaryButton("Report an Issue", Green) { go("report") }
                }
                "contacts" -> Card {
                    Text("People who get your alerts by SMS", fontWeight = FontWeight.SemiBold, color = Ink)
                    OutlinedTextField(value = contacts, onValueChange = { contacts = it },
                        label = { Text("Numbers (+91…, separated by commas)") }, modifier = Modifier.fillMaxWidth())
                    Small("They need no app and no internet: alerts arrive as normal SMS with your location link.")
                    PrimaryButton("Save", Teal) { p.contacts = contacts; toast(ctx, "Saved"); onBack() }
                }
                "safety" -> {
                    Card {
                        Text("PINs", fontWeight = FontWeight.SemiBold, color = Ink)
                        OutlinedTextField(value = normalPin, onValueChange = { normalPin = it.filter(Char::isDigit).take(6) },
                            label = { Text("Normal PIN (cancels)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = duressPin, onValueChange = { duressPin = it.filter(Char::isDigit).take(6) },
                            label = { Text("Duress PIN (looks like cancel, alerts silently)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = presses, onValueChange = { presses = it.filter(Char::isDigit).take(1) },
                            label = { Text("Power-button presses for a silent alert (3-8)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        PrimaryButton("Save", Teal) {
                            if (normalPin.length < 4 || duressPin.length < 4 || normalPin == duressPin) toast(ctx, "PINs must be 4-6 digits and different")
                            else {
                                p.normalPin = normalPin; p.duressPin = duressPin; p.powerPresses = presses.toIntOrNull() ?: 4
                                presses = p.powerPresses.toString(); toast(ctx, "Saved")
                            }
                        }
                    }
                    Card {
                        // neutral wording on purpose: ends a silent alert without showing that one exists
                        Text("Security PIN check", fontWeight = FontWeight.SemiBold, color = Ink)
                        OutlinedTextField(value = securityPin, onValueChange = { securityPin = it.filter(Char::isDigit).take(6) },
                            label = { Text("PIN") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = {
                            when (securityPin) {
                                p.normalPin.ifBlank { "1234" } -> if (p.alertStage > 0) AlertManager.imSafe(ctx)
                                p.duressPin.ifBlank { "9999" } -> AlertManager.raiseStage2(ctx, "duress")
                            }
                            securityPin = ""; toast(ctx, "Done")
                        }, modifier = Modifier.fillMaxWidth()) { Text("Check") }
                    }
                }
                "app" -> Card {
                    Text(if (TrackerService.running) "Protection is running" else "Protection is off",
                        color = if (TrackerService.running) Green else Red, fontWeight = FontWeight.Bold)
                    if (TrackerService.running) OutlinedButton(onClick = { stopProtection(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Turn off protection") }
                    else PrimaryButton("Turn on protection", Teal, null, startProtect)
                    OutlinedTextField(value = server, onValueChange = { server = it }, label = { Text("Server address") }, modifier = Modifier.fillMaxWidth())
                    PrimaryButton("Save", Teal) { p.serverUrl = server; toast(ctx, "Saved") }
                    Small("Street map: ${ZoneMap.streetCount} streets · ${ZoneMap.bandName()} band")
                }
                "about" -> AboutTrackHer()
                "demo" -> DemoControls(p, override) { override = it }
            }
        }
    }
}

@Composable
private fun AboutTrackHer() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Icon(Logo.Mark, null, tint = Color.Unspecified, modifier = Modifier.size(72.dp))
        Row {
            Text("Track", color = Navy, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("HER", color = Teal, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        }
        Text("She doesn't press anything. She doesn't need internet.\nEven switched off, she's not alone.",
            color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    }
    listOf(
        "No button needed" to "Streets are scored Secure, Caution or High-Risk for day, evening and night. Protection rises automatically when she enters a risky street.",
        "Danger detection on the phone" to "On-device AI hears screams; sensors notice struggle, a dropped phone or an unusual stop. Signals add Risk Points.",
        "Ask first, then alert" to "At 40 points: a silent \"Are you OK?\". No reply → SMS to family and the control room. A duress PIN looks like a cancel but alerts silently.",
        "Never silent" to "SMS works without internet. A last message is sent when the phone switches off. If the phone goes silent in a risky zone, the server raises the alarm.",
        "Safer routes" to "Compare the fastest and the safer walking route, with check-ins if she is late or leaves the route.",
        "Safer streets" to "Anonymous reports with photos become city tickets. The city plans repairs within its budget and residents confirm the fix.",
        "Privacy" to "Streets are scored, not people. Location is shared only in risky zones or during an alert. Reports are anonymous."
    ).forEach { (h, b) ->
        Card(padding = 14) { Text(h, color = Ink, fontWeight = FontWeight.Bold); Small(b) }
    }
    Small("Team WARRIORS · Saranathan College of Engineering, Trichy · K! Hacks 4.0, CEG Tech Forum. " +
        "Control room is a simulation; street scores are estimates from OpenStreetMap.")
}

@Composable
private fun DemoControls(p: Prefs, override: String, setOverride: (String) -> Unit) {
    val ctx = LocalContext.current
    Card {
        Text("Live readings", fontWeight = FontWeight.SemiBold, color = Ink)
        Small(p.riskStatus, Ink); Small(p.heartbeatStatus); Small(p.micReadout); Small(p.sensorReadout)
        if (p.simulating) Small("Simulating: ${p.simLabel}", Teal)
    }
    Card {
        Text("Walk into a real street", fontWeight = FontWeight.SemiBold, color = Ink)
        listOf(Zone.SECURE, Zone.CAUTION, Zone.HIGH_RISK).forEach { z ->
            OutlinedButton(onClick = {
                val pt = ZoneMap.pickStreet(z, p.lastLat, p.lastLon)
                if (pt == null) toast(ctx, "No ${z.label} street in the loaded map for this time band")
                else {
                    p.zoneOverride = "auto"; setOverride("auto"); p.simLat = pt.first.toString(); p.simLon = pt.second.toString()
                    p.simLabel = "walking in a ${z.label} street (${ZoneMap.bandName()})"; toast(ctx, "Simulating: ${z.label} street")
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(z.label) }
        }
        OutlinedButton(onClick = { p.simLat = ""; p.simLon = ""; p.simLabel = ""; toast(ctx, "Back to real GPS") },
            modifier = Modifier.fillMaxWidth()) { Text("Stop simulating (real GPS)") }
    }
    Card {
        Text("Danger signals", fontWeight = FontWeight.SemiBold, color = Ink)
        OutlinedButton(onClick = { AlertManager.requestCheckIn(ctx, "no_reply") }, modifier = Modifier.fillMaxWidth()) { Text("Risk 40-69 → \"Are you OK?\"") }
        OutlinedButton(onClick = { AlertManager.raiseStage2(ctx, "high_risk_points") }, modifier = Modifier.fillMaxWidth()) { Text("Risk 70+ → silent Stage 2") }
        OutlinedButton(onClick = { val a = p.lastLat; val b = p.lastLon; if (a != null && b != null) RatingPrompt.show(ctx, a, b) },
            modifier = Modifier.fillMaxWidth()) { Text("Ask \"How safe did that street feel?\"") }
        OutlinedButton(onClick = { AlertManager.resetForDemo(ctx); toast(ctx, "Alert state reset") }, modifier = Modifier.fillMaxWidth()) { Text("Reset alert state") }
        OutlinedButton(onClick = {
            Thread {
                val ok = ZoneMap.update(ctx, p.serverUrl)
                (ctx as Activity).runOnUiThread { toast(ctx, if (ok) "Street map: ${ZoneMap.streetCount} streets" else "Download failed") }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) { Text("Download street map now") }
    }
    Card {
        Text("Zone override (without moving)", fontWeight = FontWeight.SemiBold, color = Ink)
        (listOf("auto" to "Auto (real or simulated location)") + listOf(Zone.SECURE, Zone.CAUTION, Zone.HIGH_RISK).map { it.key to it.label })
            .forEach { (key, label) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = override == key, onClick = { setOverride(key); p.zoneOverride = key }); Text(label, color = Ink)
                }
            }
    }
}
