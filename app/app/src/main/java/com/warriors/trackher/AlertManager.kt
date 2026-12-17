package com.warriors.trackher

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The emergency brain on the phone.
 *
 *  Risk 40-69  → requestCheckIn(): "Are you OK?" for 20 s
 *      normal PIN  → cancelled
 *      duress PIN  → looks cancelled, Stage 2 (silent)
 *      no reply    → Stage 1: SMS "may need help" + amber card in control room
 *  Stage 1 + 2 min without normal PIN → Stage 2: SMS "EMERGENCY" + red card
 *  Risk 70+, power-button pattern, SOS → Stage 2 straight away (silent)
 *  Normal PIN while an alert is active  → imSafe(): SMS "she is safe", card closed
 */
object AlertManager {

    const val CHECK_IN_SECONDS = 20
    private const val STAGE2_AFTER_MS = 2 * 60 * 1000L
    private const val CHANNEL = "trackher_checkin"
    private const val CHECKIN_NOTIF_ID = 2

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile var checkInDeadline = 0L
        private set
    private var timeoutTask: Runnable? = null

    enum class Result { NORMAL_PIN, DURESS_PIN, TIMEOUT }

    // ---------- "Are you OK?" ----------

    fun requestCheckIn(context: Context, reason: String) {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (prefs.alertStage > 0 || checkInDeadline > System.currentTimeMillis()) return
        prefs.alertType = reason
        checkInDeadline = System.currentTimeMillis() + CHECK_IN_SECONDS * 1000L
        timeoutTask = Runnable { checkInResult(ctx, Result.TIMEOUT) }.also {
            main.postDelayed(it, CHECK_IN_SECONDS * 1000L)
        }
        val intent = Intent(ctx, CheckInActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        showCheckInNotification(ctx, intent)    // works from background / lock screen
        try { ctx.startActivity(intent) } catch (_: Exception) {}
    }

    fun checkInResult(context: Context, result: Result) {
        val ctx = context.applicationContext
        if (checkInDeadline == 0L) return          // already handled
        checkInDeadline = 0L
        timeoutTask?.let { main.removeCallbacks(it) }
        ctx.getSystemService(NotificationManager::class.java).cancel(CHECKIN_NOTIF_ID)
        when (result) {
            Result.NORMAL_PIN -> Prefs(ctx).alertType = ""
            Result.DURESS_PIN -> raiseStage2(ctx, "duress")
            Result.TIMEOUT -> raiseStage1(ctx, "no_reply")
        }
    }

    // ---------- stages ----------

    fun raiseStage1(context: Context, type: String) {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (prefs.alertStage >= 1) return
        prefs.alertStage = 1
        prefs.alertType = type
        prefs.stage1At = System.currentTimeMillis()
        prefs.alertAt = System.currentTimeMillis()
        val text = "TrackHER ALERT: ${name(prefs)} did not answer a safety check and may need help. " +
            "Location: ${link(prefs)} at ${now()}."
        sendSmsAndReport(ctx, type, 1, text)
    }

    fun raiseStage2(context: Context, type: String) {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (prefs.alertStage >= 2) return
        prefs.alertStage = 2
        prefs.alertAt = System.currentTimeMillis()
        prefs.alertType = type
        val text = "TrackHER EMERGENCY: ${name(prefs)} needs help now. " +
            "Location: ${link(prefs)} at ${now()}. Control room informed."
        sendSmsAndReport(ctx, type, 2, text)
    }

    /** Called every few seconds by TrackerService: Stage 1 becomes Stage 2 after 2 minutes. */
    fun tick(context: Context) {
        val prefs = Prefs(context)
        if (prefs.alertStage == 1 && System.currentTimeMillis() - prefs.stage1At >= STAGE2_AFTER_MS) {
            raiseStage2(context, prefs.alertType.ifBlank { "no_reply" })
        }
    }

    /** Server says no alert is open (control room resolved it): clear the phone's alert state. */
    fun clearIfResolved(context: Context) {
        val prefs = Prefs(context)
        if (prefs.alertStage > 0 && System.currentTimeMillis() - prefs.alertAt > 60_000 &&
            JSONArray(prefs.queue).length() == 0) {
            prefs.alertStage = 0
            prefs.alertType = ""
            prefs.alertStatus = "Alert closed by control room"
        }
    }

    /** Demo only: clear the alert state on the phone without sending any SMS. */
    fun resetForDemo(context: Context) {
        val prefs = Prefs(context)
        prefs.alertStage = 0
        prefs.alertType = ""
        prefs.alertStatus = "Reset (demo)"
        checkInDeadline = 0L
        timeoutTask?.let { main.removeCallbacks(it) }
    }

    /** She entered her NORMAL PIN while an alert is active. */
    fun imSafe(context: Context) {
        val ctx = context.applicationContext
        val prefs = Prefs(ctx)
        if (prefs.alertStage == 0) return
        prefs.alertStage = 0
        prefs.alertType = ""
        prefs.alertStatus = "No active alert"
        val text = "TrackHER: ${name(prefs)} confirmed she is safe. Please ignore the earlier alert."
        val numbers = contacts(prefs)
        val body = JSONObject().put("user_id", prefs.userId).toString()
        worker.execute {
            sendSms(ctx, numbers, text)
            postOrQueue(ctx, prefs.serverUrl + "/api/alert/cancel", body)
        }
    }

    // ---------- helpers ----------

    private fun sendSmsAndReport(ctx: Context, type: String, stage: Int, text: String) {
        val prefs = Prefs(ctx)
        val numbers = contacts(prefs)
        worker.execute {
            val smsOk = sendSms(ctx, numbers, text)
            val body = JSONObject()
                .put("user_id", prefs.userId)
                .put("name", name(prefs))
                .put("type", type)
                .put("stage", stage)
                .put("lat", prefs.lastLat ?: 0.0)
                .put("lon", prefs.lastLon ?: 0.0)
                .put("zone", prefs.currentZoneKey)
                .put("sms_sent", smsOk)
                .put("contacts", prefs.contacts)
                .toString()
            val serverOk = postOrQueue(ctx, prefs.serverUrl + "/api/alert", body)
            prefs.alertStatus = "Stage $stage (${now()}): SMS ${if (smsOk) "sent" else "FAILED"}, " +
                "server ${if (serverOk) "informed" else "offline - queued"}"
        }
    }

    /** Sends one SMS from HER phone's SIM to every contact. Works without internet. */
    fun sendSms(ctx: Context, numbers: List<String>, text: String): Boolean {
        if (numbers.isEmpty()) return false
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED) return false
        return try {
            @Suppress("DEPRECATION")
            val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31)
                ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
            val parts = sms.divideMessage(text)
            for (n in numbers) sms.sendMultipartTextMessage(n, null, parts, null, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Posts to the server; if there is no connection, keeps it in a queue (T23). */
    private fun postOrQueue(ctx: Context, url: String, json: String): Boolean {
        if (Net.token.isEmpty()) Net.token = Prefs(ctx).token
        val ok = post(url, json)
        if (!ok) synchronized(this) {
            val prefs = Prefs(ctx)
            val q = JSONArray(prefs.queue)
            q.put(JSONObject().put("url", url).put("body", json))
            prefs.queue = q.toString()
        }
        return ok
    }

    /** Send to the server in the background; if offline, keep it and send later. */
    fun postLater(context: Context, path: String, json: String) {
        val ctx = context.applicationContext
        val url = Prefs(ctx).serverUrl + path
        worker.execute { postOrQueue(ctx, url, json) }
    }

    /** Keep a message to send when the connection is back. */
    fun queueForLater(context: Context, path: String, json: String) = synchronized(this) {
        val prefs = Prefs(context)
        val q = JSONArray(prefs.queue)
        q.put(JSONObject().put("url", prefs.serverUrl + path).put("body", json))
        prefs.queue = q.toString()
    }

    /** Called after a successful heartbeat: sends everything that waited offline (T25). */
    fun flushQueue(context: Context) {
        val ctx = context.applicationContext
        worker.execute {
            synchronized(this) {
                val prefs = Prefs(ctx)
                val q = JSONArray(prefs.queue)
                if (q.length() == 0) return@synchronized
                val left = JSONArray()
                for (i in 0 until q.length()) {
                    val item = q.getJSONObject(i)
                    if (!post(item.getString("url"), item.getString("body"))) left.put(item)
                }
                prefs.queue = left.toString()
            }
        }
    }

    /** T26: phone is being powered off. Runs in the few seconds Android gives us. */
    fun lastGasp(context: Context) {
        val prefs = Prefs(context)
        val text = "TrackHER: ${name(prefs)}'s phone is being switched off. " +
            "Last location: ${link(prefs)} at ${now()}."
        sendSms(context, contacts(prefs), text)
    }

    /** T27: battery almost empty. */
    fun lowBattery(context: Context, percent: Int) {
        val prefs = Prefs(context)
        val text = "TrackHER: ${name(prefs)}'s phone battery is at $percent%. " +
            "Last location: ${link(prefs)} at ${now()}."
        worker.execute { sendSms(context.applicationContext, contacts(prefs), text) }
    }

    private fun post(url: String, json: String): Boolean = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        Net.auth(conn)
        conn.outputStream.use { it.write(json.toByteArray()) }
        val ok = conn.responseCode == 200
        conn.disconnect()
        ok
    } catch (e: Exception) {
        false  // Phase 4: keep in a queue and retry when back online
    }

    private fun contacts(p: Prefs) = p.contacts.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    private fun name(p: Prefs) = p.name.ifBlank { "TrackHER user" }
    private fun now() = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
    private fun link(p: Prefs): String {
        val lat = p.lastLat ?: return "location not available yet"
        val lon = p.lastLon ?: return "location not available yet"
        return "https://maps.google.com/?q=%.6f,%.6f".format(Locale.US, lat, lon)
    }

    private fun showCheckInNotification(ctx: Context, intent: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "TrackHER safety check", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null); enableVibration(false) })
        val pi = PendingIntent.getActivity(ctx, 1, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("TrackHER")
            .setContentText("Tap to respond")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        nm.notify(CHECKIN_NOTIF_ID, n)
    }
}
