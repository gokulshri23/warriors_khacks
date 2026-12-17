package com.warriors.trackher

import android.content.Context
import java.util.UUID

/** Small settings store on the phone (survives app restarts). */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("trackher", Context.MODE_PRIVATE)

    val userId: String
        get() = p.getString("user_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("user_id", it).apply()
        }

    var name: String
        get() = p.getString("name", "") ?: ""
        set(v) = p.edit().putString("name", v.trim()).apply()

    /** Comma-separated numbers in +91XXXXXXXXXX format. */
    var contacts: String
        get() = p.getString("contacts", "") ?: ""
        set(v) = p.edit().putString("contacts", v.replace(" ", "")).apply()

    var serverUrl: String
        get() = p.getString("server_url", "http://127.0.0.1:8001") ?: "http://127.0.0.1:8001"
        set(v) = p.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    /** "auto" or a Zone key. Demo only: forces the zone without walking anywhere. */
    var zoneOverride: String
        get() = p.getString("zone_override", "auto") ?: "auto"
        set(v) = p.edit().putString("zone_override", v).apply()

    var protecting: Boolean
        get() = p.getBoolean("protecting", false)
        set(v) = p.edit().putBoolean("protecting", v).apply()

    // Latest known position: also used later for the last-gasp SMS.
    fun saveLocation(lat: Double, lon: Double, time: Long) {
        p.edit().putString("last_lat", lat.toString()).putString("last_lon", lon.toString())
            .putLong("last_time", time).apply()
    }
    val lastLat: Double? get() = p.getString("last_lat", null)?.toDoubleOrNull()
    val lastLon: Double? get() = p.getString("last_lon", null)?.toDoubleOrNull()

    // Status shown on the main screen.
    var currentZone: String
        get() = p.getString("current_zone", "-") ?: "-"
        set(v) = p.edit().putString("current_zone", v).apply()
    var heartbeatStatus: String
        get() = p.getString("hb_status", "No heartbeat sent yet") ?: ""
        set(v) = p.edit().putString("hb_status", v).apply()

    // ---------- PINs (demo: stored on the phone only) ----------
    var normalPin: String
        get() = p.getString("normal_pin", "") ?: ""
        set(v) = p.edit().putString("normal_pin", v.trim()).apply()
    var duressPin: String
        get() = p.getString("duress_pin", "") ?: ""
        set(v) = p.edit().putString("duress_pin", v.trim()).apply()

    // ---------- alert state ----------
    /** 0 = no alert, 1 = Stage 1 (amber), 2 = Stage 2 (red) */
    var alertStage: Int
        get() = p.getInt("alert_stage", 0)
        set(v) = p.edit().putInt("alert_stage", v).apply()
    var alertType: String
        get() = p.getString("alert_type", "") ?: ""
        set(v) = p.edit().putString("alert_type", v).apply()
    var stage1At: Long
        get() = p.getLong("stage1_at", 0L)
        set(v) = p.edit().putLong("stage1_at", v).apply()
    var alertStatus: String
        get() = p.getString("alert_status", "") ?: ""
        set(v) = p.edit().putString("alert_status", v).apply()

    // ---------- Phase 4 ----------
    var riskStatus: String
        get() = p.getString("risk_status", "Risk Points: 0") ?: ""
        set(v) = p.edit().putString("risk_status", v).apply()
    /** How many quick power-button presses send the silent alert (must not clash with the phone's own SOS). */
    var powerPresses: Int
        get() = p.getInt("power_presses", 4)
        set(v) = p.edit().putInt("power_presses", v.coerceIn(3, 8)).apply()
    var lowBatterySent: Boolean
        get() = p.getBoolean("low_battery_sent", false)
        set(v) = p.edit().putBoolean("low_battery_sent", v).apply()
    /** Server messages that failed (no internet), sent again when the connection is back. */
    var queue: String
        get() = p.getString("queue", "[]") ?: "[]"
        set(v) = p.edit().putString("queue", v).apply()
    var alertAt: Long
        get() = p.getLong("alert_at", 0L)
        set(v) = p.edit().putLong("alert_at", v).apply()
    var currentZoneKey: String
        get() = p.getString("current_zone_key", "") ?: ""
        set(v) = p.edit().putString("current_zone_key", v).apply()
    var sensorReadout: String
        get() = p.getString("sensor_readout", "Sensor: not running") ?: ""
        set(v) = p.edit().putString("sensor_readout", v).apply()
    var micReadout: String
        get() = p.getString("mic_readout", "Mic: off (only listens in risky zones)") ?: ""
        set(v) = p.edit().putString("mic_readout", v).apply()
    /** Demo: simulated position (empty = use real GPS) */
    var simLat: String
        get() = p.getString("sim_lat", "") ?: ""
        set(v) = p.edit().putString("sim_lat", v).apply()
    var simLon: String
        get() = p.getString("sim_lon", "") ?: ""
        set(v) = p.edit().putString("sim_lon", v).apply()
    var simLabel: String
        get() = p.getString("sim_label", "") ?: ""
        set(v) = p.edit().putString("sim_label", v).apply()
    val simulating: Boolean get() = simLat.isNotEmpty() && simLon.isNotEmpty()

    // ---------- Safe Journey ----------
    var journeyActive: Boolean
        get() = p.getBoolean("j_active", false)
        set(v) = p.edit().putBoolean("j_active", v).apply()
    var journeyDest: String
        get() = p.getString("j_dest", "") ?: ""
        set(v) = p.edit().putString("j_dest", v).apply()
    var journeyDestLat: String
        get() = p.getString("j_lat", "") ?: ""
        set(v) = p.edit().putString("j_lat", v).apply()
    var journeyDestLon: String
        get() = p.getString("j_lon", "") ?: ""
        set(v) = p.edit().putString("j_lon", v).apply()
    var journeyStart: Long
        get() = p.getLong("j_start", 0L)
        set(v) = p.edit().putLong("j_start", v).apply()
    var journeyEta: Long
        get() = p.getLong("j_eta", 0L)
        set(v) = p.edit().putLong("j_eta", v).apply()
    var journeyRoute: String
        get() = p.getString("j_route", "[]") ?: "[]"
        set(v) = p.edit().putString("j_route", v).apply()
    var journeyInfo: String
        get() = p.getString("j_info", "") ?: ""
        set(v) = p.edit().putString("j_info", v).apply()
    var journeyOverdueAsked: Boolean
        get() = p.getBoolean("j_overdue", false)
        set(v) = p.edit().putBoolean("j_overdue", v).apply()
    var journeySummary: String
        get() = p.getString("j_summary", "") ?: ""
        set(v) = p.edit().putString("j_summary", v).apply()
    /** ticket ids this phone reported, comma-separated (to show their status) */
    var myTickets: String
        get() = p.getString("my_tickets", "") ?: ""
        set(v) = p.edit().putString("my_tickets", v).apply()

    // ---------- login ----------
    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v).apply()
    var phone: String
        get() = p.getString("phone", "") ?: ""
        set(v) = p.edit().putString("phone", v).apply()
    fun setUserId(id: String) = p.edit().putString("user_id", id).apply()

    // street she is on now (worked out by the background service)
    var streetName: String
        get() = p.getString("street_name", "") ?: ""
        set(v) = p.edit().putString("street_name", v).apply()
    var streetScore: Int
        get() = p.getInt("street_score", -1)
        set(v) = p.edit().putInt("street_score", v).apply()

    // ---------- trips ----------
    var journeyLenM: Int
        get() = p.getInt("j_len", 0)
        set(v) = p.edit().putInt("j_len", v).apply()
    var journeyScore: Int
        get() = p.getInt("j_score", -1)
        set(v) = p.edit().putInt("j_score", v).apply()
    var journeyKind: String
        get() = p.getString("j_kind", "") ?: ""
        set(v) = p.edit().putString("j_kind", v).apply()
    /** last trips, newest first: JSON array of {dest, minutes, km, score, kind, ts, arrived} */
    var journeyHistory: String
        get() = p.getString("j_history", "[]") ?: "[]"
        set(v) = p.edit().putString("j_history", v).apply()
    var lastTrip: String
        get() = p.getString("j_last", "") ?: ""
        set(v) = p.edit().putString("j_last", v).apply()
    /** true right after arriving: the app opens the "You're safe" screen */
    var showSafe: Boolean
        get() = p.getBoolean("j_show_safe", false)
        set(v) = p.edit().putBoolean("j_show_safe", v).apply()
}
