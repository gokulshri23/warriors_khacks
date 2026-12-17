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
    class Street(val id: String, val zones: Array<String>, val lat: DoubleArray, val lon: DoubleArray,
                 val scores: IntArray, val name: String)

    /** What the map screen draws. */
    fun all(): List<Street> = streets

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
            val scores = if (s.length() >= 8) intArrayOf(s.getInt(5), s.getInt(6), s.getInt(7)) else intArrayOf(-1, -1, -1)
            val name = if (s.length() >= 9) s.getString(8) else "Street"
            list += Street(s.getString(0), arrayOf(s.getString(1), s.getString(2), s.getString(3)), lat, lon, scores, name)
        }
        streets = list
    }

    /** Nearest street within 40 m right now: (name, safety score 0-100, zone) or null. */
    fun streetAt(lat: Double, lon: Double): Triple<String, Int, Zone>? {
        val band = currentBand()
        var best = Double.MAX_VALUE
        var found: Street? = null
        val kx = 111_320.0 * cos(Math.toRadians(lat))
        val ky = 110_540.0
        for (s in streets) for (i in 0 until s.lat.size - 1) {
            val d = segmentDistance((lon - s.lon[i]) * kx, (lat - s.lat[i]) * ky,
                (s.lon[i + 1] - s.lon[i]) * kx, (s.lat[i + 1] - s.lat[i]) * ky)
            if (d < best) { best = d; found = s }
        }
        val s = found ?: return null
        if (best > MATCH_METRES) return null
        return Triple(s.name, s.scores[band], Zone.fromKey(s.zones[band]) ?: Zone.UNVERIFIED)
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

    /**
     * Demo: the middle of the nearest street that is in [zone] right now (current time band).
     * Returns lat, lon or null if no such street is loaded.
     */
    fun pickStreet(zone: Zone, nearLat: Double?, nearLon: Double?): Pair<Double, Double>? {
        val band = currentBand()
        val candidates = streets.filter { it.zones[band] == zone.key && it.lat.size >= 2 }
        if (candidates.isEmpty()) return null
        val best = if (nearLat == null || nearLon == null) candidates.first() else candidates.minByOrNull {
            val m = it.lat.size / 2
            (it.lat[m] - nearLat) * (it.lat[m] - nearLat) + (it.lon[m] - nearLon) * (it.lon[m] - nearLon)
        }!!
        val m = best.lat.size / 2
        // a point exactly on the street, between two of its points
        return Pair((best.lat[m - 1] + best.lat[m]) / 2, (best.lon[m - 1] + best.lon[m]) / 2)
    }

    /** Distance from point P to the segment from (0,0) to B, all in metres. */
    private fun segmentDistance(px: Double, py: Double, bx: Double, by: Double): Double {
        val len2 = bx * bx + by * by
        val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }
}
