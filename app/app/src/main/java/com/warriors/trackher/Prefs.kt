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
}
