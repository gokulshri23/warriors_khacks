package com.warriors.trackher

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.hypot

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
 * Time-aware street map (T2, T3). Downloaded from the server, saved on the phone,
 * so zone detection keeps working offline. Each street has a zone for Day, Evening and Night;
 * the phone picks the band from its own clock.
 */
object ZoneMap {
    private class Street(val zones: Array<String>, val lat: DoubleArray, val lon: DoubleArray)

    @Volatile private var streets: List<Street> = emptyList()
    private const val FILE = "zones.json"
    private const val MATCH_METRES = 40.0

    val streetCount get() = streets.size

    /** 0 = Day 06-18, 1 = Evening 18-21, 2 = Night 21-06 */
    fun currentBand(): Int {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (h in 6..17) 0 else if (h in 18..20) 1 else 2
    }

    fun bandName() = arrayOf("Day", "Evening", "Night")[currentBand()]

    /** Load the saved copy (works without internet). */
    fun load(ctx: Context) {
        val f = File(ctx.filesDir, FILE)
        if (f.exists()) parse(f.readText())
    }

    /** Download the newest map from the server and save it. Call from a background thread. */
    fun update(ctx: Context, serverUrl: String): Boolean = try {
        val conn = URL("$serverUrl/api/zones/compact").openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 15_000
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        parse(text)
        File(ctx.filesDir, FILE).writeText(text)
        true
    } catch (e: Exception) {
        false
    }

    private fun parse(text: String) {
        val arr = JSONArray(text)
        val list = ArrayList<Street>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.getJSONArray(i)
            val pts = s.getJSONArray(4)
            val lat = DoubleArray(pts.length()) { pts.getJSONArray(it).getDouble(0) }
            val lon = DoubleArray(pts.length()) { pts.getJSONArray(it).getDouble(1) }
            list += Street(arrayOf(s.getString(1), s.getString(2), s.getString(3)), lat, lon)
        }
        streets = list
    }

    /** Zone of the nearest street within 40 m, for the current time band. Unknown → Unverified. */
    fun zoneAt(lat: Double, lon: Double): Zone {
        val band = currentBand()
        var best = Double.MAX_VALUE
        var zone: Zone = Zone.UNVERIFIED
        val kx = 111_320.0 * cos(Math.toRadians(lat))   // metres per degree of longitude here
        val ky = 110_540.0                                // metres per degree of latitude
        for (s in streets) {
            for (i in 0 until s.lat.size - 1) {
                val d = segmentDistance(
                    (lon - s.lon[i]) * kx, (lat - s.lat[i]) * ky,
                    (s.lon[i + 1] - s.lon[i]) * kx, (s.lat[i + 1] - s.lat[i]) * ky)
                if (d < best) {
                    best = d
                    zone = Zone.fromKey(s.zones[band]) ?: Zone.UNVERIFIED
                }
            }
        }
        return if (best <= MATCH_METRES) zone else Zone.UNVERIFIED
    }

    /** Distance from point P to the segment from (0,0) to B, all in metres. */
    private fun segmentDistance(px: Double, py: Double, bx: Double, by: Double): Double {
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }
}
