package com.warriors.trackher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Always-running background protection (foreground service):
 * - follows her location
 * - works out the zone (Secure / Caution / High-Risk / Unverified)
 * - sends a heartbeat to the server: every 20 s in High-Risk, every 60 s in Caution,
 *   none in Secure, and immediately whenever the zone changes.
 */
class TrackerService : Service(), LocationListener {

    private lateinit var prefs: Prefs
    private lateinit var locationManager: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()

    private var lastLocation: Location? = null
    private var lastZone: Zone? = null
    private var lastZoneAlertAt = 0L
    private var lastSentAt = 0L
    private lateinit var sensors: SafetySensors
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var scream: ScreamDetector

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Net.token = prefs.token
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        sensors = SafetySensors(this) { lastZone }
        scream = ScreamDetector(this) {
            handler.post { RiskEngine.add(this, "scream", 40, lastZone) }
        }
        running = true
        // Keep the CPU awake so sensors keep working with the screen off
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TrackHER::protection").apply { acquire() }
        createChannel()
        val n = buildNotification("Starting…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // add "microphone" only if the permission is given, otherwise Android 14 refuses to start
            val micOk = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
                (if (micOk && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            startForeground(NOTIF_ID, n, type)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        prefs.protecting = true
        ZoneMap.load(this)       // saved copy: works offline
        refreshZoneMap()
        startLocationUpdates()
        sensors.start()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        running = false
        scream.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        sensors.stop()
        try { locationManager.removeUpdates(this) } catch (_: Exception) {}
        network.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------- location ----------

    private fun startLocationUpdates() {
        try {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(provider, 5_000L, 0f, this, Looper.getMainLooper())
                    locationManager.getLastKnownLocation(provider)?.let { onLocationChanged(it) }
                }
            }
        } catch (e: SecurityException) {
            prefs.heartbeatStatus = "Location permission missing"
        }
    }

    override fun onLocationChanged(location: Location) {
        if (prefs.simulating) return   // demo: keep the simulated position
        val old = lastLocation
        // Prefer accurate fixes; ignore a worse network fix right after a good GPS fix.
        if (old != null && location.provider == LocationManager.NETWORK_PROVIDER &&
            old.provider == LocationManager.GPS_PROVIDER && location.time - old.time < 20_000) return
        lastLocation = location
        prefs.saveLocation(location.latitude, location.longitude, location.time)
        sensors.onLocation(location)
        tick()
    }

    @Deprecated("Needed for Android 8-10")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    // ---------- zone + heartbeat ----------

    private fun currentZone(loc: Location): Zone =
        Zone.fromKey(prefs.zoneOverride) ?: ZoneMap.zoneAt(loc.latitude, loc.longitude)

    private var lastMapUpdate = 0L
    private var lastRiskyLoc: Location? = null

    /** Download the newest street map (every 30 min, and at start). */
    private fun refreshZoneMap() {
        lastMapUpdate = System.currentTimeMillis()
        val url = prefs.serverUrl
        network.execute { ZoneMap.update(this, url) }
    }

    private fun tick() {
        if (System.currentTimeMillis() - lastMapUpdate > 30 * 60_000L) refreshZoneMap()
        // Demo: use the simulated position instead of GPS
        if (prefs.simulating) {
            val lat = prefs.simLat.toDouble(); val lon = prefs.simLon.toDouble()
            val cur = lastLocation
            if (cur == null || cur.provider != "simulated" || cur.latitude != lat || cur.longitude != lon) {
                lastLocation = Location("simulated").apply {
                    latitude = lat; longitude = lon; time = System.currentTimeMillis()
                }
                prefs.saveLocation(lat, lon, System.currentTimeMillis())
            }
        } else if (lastLocation?.provider == "simulated") {
            lastLocation = null   // back to real GPS: wait for the next real fix
            startLocationUpdates()
        }
        AlertManager.tick(this)  // Stage 1 → Stage 2 after 2 minutes without cancel
        sensors.tick()
        // Scream AI listens only where it matters: High-Risk, or Caution/Unverified after 6 PM
        val z = lastZone
        val wantMic = z == Zone.HIGH_RISK ||
            ((z == Zone.CAUTION || z == Zone.UNVERIFIED) && ZoneMap.currentBand() >= 1)
        if (wantMic && !scream.isRunning) scream.start()
        if (!wantMic && scream.isRunning) scream.stop()
        val loc = lastLocation ?: run {
            updateNotification("Waiting for location…")
            return
        }
        val zone = currentZone(loc)
        // 1-tap rating when she LEAVES a risky street
        val wasRisky = lastZone == Zone.CAUTION || lastZone == Zone.HIGH_RISK || lastZone == Zone.UNVERIFIED
        if (wasRisky && (zone == Zone.SECURE || zone == Zone.SAVED_PLACE)) {
            lastRiskyLoc?.let { RatingPrompt.show(this, it.latitude, it.longitude) }
        }
        if (zone == Zone.CAUTION || zone == Zone.HIGH_RISK || zone == Zone.UNVERIFIED) lastRiskyLoc = loc
        JourneyManager.tick(this, loc, zone)
        // street name + score for the Home screen (done here, not on the screen, to keep the UI smooth)
        val st = ZoneMap.streetAt(loc.latitude, loc.longitude)
        prefs.streetName = st?.first ?: ""
        prefs.streetScore = st?.second ?: -1
        prefs.currentZoneKey = zone.key
        prefs.currentZone = if (prefs.zoneOverride == "auto")
            "${zone.label} · ${ZoneMap.bandName()} map · ${ZoneMap.streetCount} streets loaded"
        else "${zone.label} (demo override)"
        val now = System.currentTimeMillis()
        val zoneChanged = zone != lastZone
        // Pop-up the moment she walks into a High-Risk street (not repeated within 1 minute)
        if (zoneChanged && zone == Zone.HIGH_RISK && now - lastZoneAlertAt > 60_000) {
            lastZoneAlertAt = now
            showZoneAlert(prefs.streetName)
        }
        val due = zone.heartbeatSec?.let { now - lastSentAt >= it * 1000L } ?: false
        if (zoneChanged || due) {
            lastZone = zone
            lastSentAt = now
            sendHeartbeat(loc, zone)
        }
        updateNotification("${zone.label} · ${ZoneMap.bandName()}")
    }

    private fun batteryPercent(): Int =
        (getSystemService(BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun sendHeartbeat(loc: Location, zone: Zone) {
        val body = JSONObject()
            .put("user_id", prefs.userId)
            .put("name", prefs.name.ifBlank { "TrackHER user" })
            .put("lat", loc.latitude)
            .put("lon", loc.longitude)
            .put("battery", batteryPercent())
            .put("zone", zone.key)
            .put("contacts", prefs.contacts)
            .put("simulated", prefs.simulating)
            .toString()
        val url = prefs.serverUrl + "/api/heartbeat"
        network.execute {
            val time = SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date())
            prefs.heartbeatStatus = try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                Net.auth(conn)
                conn.outputStream.use { it.write(body.toByteArray()) }
                val code = conn.responseCode
                val reply = if (code == 200) conn.inputStream.bufferedReader().use { it.readText() } else ""
                conn.disconnect()
                if (code == 200) {
                    AlertManager.flushQueue(this)
                    // Control room resolved the alert → clear it on the phone too
                    val alertOpen = try { JSONObject(reply).optBoolean("alert_open", true) } catch (_: Exception) { true }
                    if (!alertOpen) AlertManager.clearIfResolved(this)
                }
                if (code == 200) "Heartbeat OK at $time (${zone.label})"
                else if (code == 401) "Not logged in: open the app and log in again"
                else "Server answered $code at $time"
            } catch (e: Exception) {
                // Phase 4 adds a queue + SMS fallback here.
                "Heartbeat FAILED at $time: ${e.message}"
            }
        }
    }

    // ---------- notification ----------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "TrackHER protection", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(channel)
        val zoneChannel = NotificationChannel(ZONE_CHANNEL_ID, "High-Risk street warnings", NotificationManager.IMPORTANCE_HIGH)
        zoneChannel.description = "Pop-up when you walk into a High-Risk street"
        zoneChannel.enableVibration(true)
        zoneChannel.vibrationPattern = longArrayOf(0, 400, 200, 400)
        nm.createNotificationChannel(zoneChannel)
    }

    /** Full-screen pop-up (same way as "Are you OK?") + vibration when she enters a High-Risk street. */
    private fun showZoneAlert(street: String) {
        val intent = Intent(this, ZoneAlertActivity::class.java)
            .putExtra("street", street)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(this, 2, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val where = if (street.isNotBlank()) street else "This street"
        val n = NotificationCompat.Builder(this, ZONE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("High-Risk street: stay alert")
            .setContentText("$where is High-Risk at this hour. TrackHER is watching closely.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVibrate(longArrayOf(0, 400, 200, 400))
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(ZONE_NOTIF_ID, n)
        } catch (_: SecurityException) { /* notifications not allowed */ }
        try { startActivity(intent) } catch (_: Exception) {}
    }

    private fun buildNotification(zoneText: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("TrackHER is protecting you")
            .setContentText(zoneText)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun updateNotification(zoneText: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(zoneText))
    }

    companion object {
        /** true while the background protection is really running */
        @Volatile var running = false
        private const val CHANNEL_ID = "trackher_protection"
        private const val NOTIF_ID = 1
        private const val ZONE_CHANNEL_ID = "trackher_zone_alert"
        private const val ZONE_NOTIF_ID = 7
    }
}
