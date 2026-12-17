package com.warriors.trackher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.sqrt

/**
 * Risk Points (T8-T11, T14, T18). Signals fade after 2 minutes.
 *   40-69 → "Are you OK?"      70+ → silent Stage 2
 */
object RiskEngine {
    private data class Signal(val name: String, val points: Int, val at: Long)
    private val signals = mutableListOf<Signal>()
    private const val FADE_MS = 2 * 60 * 1000L

    fun zonePoints(zone: Zone?) = when (zone) {
        Zone.HIGH_RISK -> 15
        Zone.CAUTION, Zone.UNVERIFIED -> 5
        else -> 0
    }

    private var lastAddAt = 0L

    @Synchronized
    fun add(context: Context, name: String, points: Int, zone: Zone?) {
        if (zone == Zone.SAVED_PLACE) return
        val now = System.currentTimeMillis()
        lastAddAt = now
        signals.removeAll { now - it.at > FADE_MS }
        signals += Signal(name, points, now)
        val total = signals.sumOf { it.points } + zonePoints(zone)
        val prefs = Prefs(context)
        val detail = (signals.map { "${it.name} +${it.points}" } + "zone +${zonePoints(zone)}").joinToString(", ")
        val action = when {
            prefs.alertStage > 0 -> " → ignored: an alert is already active (press Demo: reset alert state)"
            total >= 70 -> " → silent Stage 2 alert"
            total >= 40 -> " → asking \"Are you OK?\""
            else -> " → watching (40 needed to ask)"
        }
        prefs.riskStatus = "Risk Points: $total ($detail)$action"
        when {
            prefs.alertStage > 0 -> {}
            total >= 70 -> { signals.clear(); AlertManager.raiseStage2(context, "high_risk_points") }
            total >= 40 -> { signals.clear(); AlertManager.requestCheckIn(context, "no_reply") }
        }
    }

    @Synchronized
    fun refresh(context: Context, zone: Zone?) {
        val now = System.currentTimeMillis()
        val expired = signals.removeAll { now - it.at > FADE_MS }
        // keep the last result on screen for 30 s so you can read it
        if (now - lastAddAt > 30_000 && (expired || signals.isEmpty())) {
            val total = signals.sumOf { it.points } + zonePoints(zone)
            Prefs(context).riskStatus = "Risk Points: $total (zone +${zonePoints(zone)})"
        }
    }
}

/**
 * Phone sensors that work without any button press:
 *  - struggle: violent shaking (T9, +30)
 *  - drop / impact (T10, +20) and not picked up within 30 s (+15)
 *  - unusual stop over 5 min in Caution / High-Risk (T11, +15)
 *  - power-button pattern → silent Stage 2 (T19)
 *  - phone switching off → last-gasp SMS (T26)
 *  - battery at 5% → low-battery SMS (T27)
 */
class SafetySensors(private val ctx: Context, private val zone: () -> Zone?) : SensorEventListener {

    private val prefs = Prefs(ctx)
    private val sensorManager = ctx.getSystemService(SensorManager::class.java)

    // struggle
    private val strongHits = ArrayDeque<Long>()
    private var lastStruggle = 0L
    // drop
    private var freeFallStart = 0L
    private var freeFallEnd = 0L
    private var lastDrop = 0L
    private var dropWaitingPickup = 0L
    // unusual stop
    private var stopAnchor: Location? = null
    private var stopSince = 0L
    private var stopFlagged = false
    // power button
    private val screenEvents = ArrayDeque<Long>()
    // live readout for testing
    private var peak = 0f
    private var maxHits = 0
    private var samples = 0

    companion object {
        const val STRONG = 18f   // m/s² (~1.8 g) counts as a strong jolt
        const val HITS_NEEDED = 5
        const val IMPACT = 18f   // m/s² impact after a free fall
    }

    private fun risky() = zone().let { it == Zone.CAUTION || it == Zone.HIGH_RISK || it == Zone.UNVERIFIED }

    fun start() {
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction("android.intent.action.QUICKBOOT_POWEROFF")
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else ctx.registerReceiver(receiver, filter)
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        try { ctx.unregisterReceiver(receiver) } catch (_: Exception) {}
    }

    /** Called every 5 s by TrackerService. */
    fun tick() {
        prefs.sensorReadout = "Sensor: peak ${"%.1f".format(peak)} m/s² · strong jolts $maxHits/$HITS_NEEDED " +
            "· ${samples / 5} readings/s (shake = $HITS_NEEDED jolts over ${STRONG.toInt()} in 3 s)"
        peak = 0f
        maxHits = 0
        samples = 0
        val now = SystemClock.elapsedRealtime()
        if (dropWaitingPickup > 0 && now - dropWaitingPickup > 30_000) {
            dropWaitingPickup = 0
            RiskEngine.add(ctx, "not picked up", 15, zone())
        }
        RiskEngine.refresh(ctx, zone())
    }

    // ---------- accelerometer ----------

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val m = sqrt(x * x + y * y + z * z)          // 9.8 when still
        val now = SystemClock.elapsedRealtime()

        if (m > peak) peak = m
        samples++

        // Struggle: 8+ strong jolts (over ~2 g) within 3 seconds
        if (m > STRONG) {
            strongHits.addLast(now)
            while (strongHits.isNotEmpty() && now - strongHits.first() > 3_000) strongHits.removeFirst()
            if (strongHits.size > maxHits) maxHits = strongHits.size
            if (strongHits.size >= HITS_NEEDED && now - lastStruggle > 15_000) {
                lastStruggle = now
                strongHits.clear()
                RiskEngine.add(ctx, "struggle", 30, zone())
                return
            }
        }

        // Drop: free fall (near 0 g) for 100 ms+, then an impact within 1 s (a bed is soft: low limit)
        if (m < 3.0f) {
            if (freeFallStart == 0L) freeFallStart = now
        } else {
            if (freeFallStart != 0L && now - freeFallStart >= 100) freeFallEnd = now
            freeFallStart = 0L
        }
        if (freeFallEnd != 0L && m > IMPACT && now - freeFallEnd < 1_000 && now - lastDrop > 15_000) {
            lastDrop = now
            freeFallEnd = 0L
            dropWaitingPickup = now
            RiskEngine.add(ctx, "phone drop", 20, zone())
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------- unusual stop ----------

    fun onLocation(loc: Location) {
        if (!risky()) { stopAnchor = null; return }
        val anchor = stopAnchor
        if (anchor == null || anchor.distanceTo(loc) > 25f) {
            stopAnchor = loc
            stopSince = System.currentTimeMillis()
            stopFlagged = false
        } else if (!stopFlagged && System.currentTimeMillis() - stopSince > 5 * 60_000L) {
            stopFlagged = true
            // standing still 5+ min: High-Risk street → +25 (with the zone's +15 = 40 → "Are you OK?")
            RiskEngine.add(ctx, "unusual stop", if (zone() == Zone.HIGH_RISK) 25 else 15, zone())
        }
    }

    // ---------- broadcasts ----------

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> onPowerPress()
                Intent.ACTION_USER_PRESENT -> dropWaitingPickup = 0   // she unlocked: phone picked up
                Intent.ACTION_SHUTDOWN, "android.intent.action.QUICKBOOT_POWEROFF" ->
                    if (risky()) AlertManager.lastGasp(ctx)
                Intent.ACTION_BATTERY_CHANGED -> onBattery(intent)
            }
        }
    }

    private fun onPowerPress() {
        val now = SystemClock.elapsedRealtime()
        screenEvents.addLast(now)
        while (screenEvents.isNotEmpty() && now - screenEvents.first() > 3_000) screenEvents.removeFirst()
        if (screenEvents.size >= prefs.powerPresses) {
            screenEvents.clear()
            AlertManager.raiseStage2(ctx, "power_button")
            // one tiny vibration so she knows it worked; nothing on screen
            ctx.getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun onBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        if (pct <= 5 && !prefs.lowBatterySent && risky()) {
            prefs.lowBatterySent = true
            AlertManager.lowBattery(ctx, pct)
        } else if (pct >= 10 && prefs.lowBatterySent) {
            prefs.lowBatterySent = false
        }
    }
}
