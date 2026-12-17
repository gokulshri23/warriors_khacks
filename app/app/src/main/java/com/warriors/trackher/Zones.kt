package com.warriors.trackher

import android.location.Location

/**
 * Zone levels. heartbeatSec = how often the phone reports to the server in that zone
 * (null = no heartbeat, so no silence alarm either).
 */
enum class Zone(val key: String, val label: String, val heartbeatSec: Int?) {
    SECURE("secure", "Secure Zone", null),
    CAUTION("caution", "Caution Zone", 60),
    HIGH_RISK("high_risk", "High-Risk Zone", 20),
    UNVERIFIED("unverified", "Unverified Zone", 60),
    SAVED_PLACE("saved_place", "Saved place", null);

    companion object {
        fun fromKey(key: String) = values().firstOrNull { it.key == key }
    }
}

/**
 * PHASE 1 PLACEHOLDER: a few sample circles in Trichy.
 * Phase 2 replaces this with the real street map (Day / Evening / Night) from the server.
 */
object ZoneMap {
    private data class Area(val lat: Double, val lon: Double, val radiusM: Float, val zone: Zone)

    private val sample = listOf(
        Area(10.8054, 78.6861, 120f, Zone.SECURE),
        Area(10.8070, 78.6883, 120f, Zone.CAUTION),
        Area(10.8086, 78.6913, 150f, Zone.HIGH_RISK),
    )

    fun zoneAt(lat: Double, lon: Double): Zone {
        val result = FloatArray(1)
        for (a in sample) {
            Location.distanceBetween(lat, lon, a.lat, a.lon, result)
            if (result[0] <= a.radiusM) return a.zone
        }
        return Zone.UNVERIFIED  // no data here: treated like Caution
    }
}
