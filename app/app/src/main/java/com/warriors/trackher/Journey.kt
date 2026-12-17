package com.warriors.trackher

import android.content.Context
import android.location.Location
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Safe Journey (T12, T13):
 *  - she picks a destination, the server offers the FASTEST and the SAFER walking route
 *  - while walking: ETA countdown, route deviation adds Risk Points,
 *    not arrived 10 min after ETA → "Are you OK?"
 *  - arrival (within 60 m) ends the journey and tells her contacts she is safe
 */
object JourneyManager {

    data class RouteOption(val coords: List<Pair<Double, Double>>, val lengthM: Int, val minutes: Int,
                           val avgScore: Int, val highRiskPct: Int, val cautionPct: Int, val streets: List<String>)

    data class Routes(val fastest: RouteOption, val safer: RouteOption, val same: Boolean, val band: String,
                      val gapM: Int = 0)

    private const val ARRIVE_M = 60f
    private const val DEVIATION_M = 150.0
    private const val OVERDUE_MS = 10 * 60_000L

    private var lastDeviationAt = 0L

    /** Ask the server for both routes. Call from a background thread. */
    fun fetchRoutes(serverUrl: String, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Routes {
        val url = "$serverUrl/api/route?from_lat=$fromLat&from_lon=$fromLon&to_lat=$toLat&to_lon=$toLon"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 20_000
        val code = conn.responseCode
        val text = (if (code == 200) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
        conn.disconnect()
        val j = JSONObject(text)
        if (code != 200) throw Exception(j.optString("detail", "Route not found"))
        fun opt(o: JSONObject): RouteOption {
            val c = o.getJSONArray("coords")
            val pts = (0 until c.length()).map { c.getJSONArray(it).let { p -> Pair(p.getDouble(0), p.getDouble(1)) } }
            val pct = o.getJSONObject("percent")
            val st = o.getJSONArray("streets")
            return RouteOption(pts, o.getInt("length_m"), o.getInt("minutes"), o.getInt("avg_score"),
                pct.optInt("high_risk"), pct.optInt("caution"), (0 until st.length()).map { st.getString(it) })
        }
        return Routes(opt(j.getJSONObject("fastest")), opt(j.getJSONObject("safer")),
            j.optBoolean("same"), j.optString("band"), j.optInt("gap_m"))
    }

    fun start(ctx: Context, destName: String, destLat: Double, destLon: Double, route: RouteOption, kind: String) {
        val p = Prefs(ctx)
        val arr = JSONArray()
        route.coords.forEach { arr.put(JSONArray().put(it.first).put(it.second)) }
        p.journeyActive = true
        p.journeyDest = destName
        p.journeyDestLat = destLat.toString(); p.journeyDestLon = destLon.toString()
        p.journeyStart = System.currentTimeMillis()
        p.journeyEta = System.currentTimeMillis() + route.minutes * 60_000L
        p.journeyRoute = arr.toString()
        p.journeyInfo = "$kind route · ${route.minutes} min · ${"%.1f".format(route.lengthM / 1000.0)} km · " +
            "avg safety ${route.avgScore}/100"
        p.journeyOverdueAsked = false
        p.journeySummary = ""
        p.journeyLenM = route.lengthM
        p.journeyScore = route.avgScore
        p.journeyKind = kind
    }

    /** End the journey. arrived=true sends the "reached safely" SMS. */
    fun end(ctx: Context, arrived: Boolean) {
        val p = Prefs(ctx)
        if (!p.journeyActive) return
        val mins = ((System.currentTimeMillis() - p.journeyStart) / 60_000).toInt()
        p.journeyActive = false
        p.journeySummary = (if (arrived) "You're safe! Reached ${p.journeyDest}" else "Journey ended") +
            " · $mins min · ${p.journeyInfo}"
        val trip = JSONObject().put("dest", p.journeyDest).put("minutes", mins)
            .put("km", p.journeyLenM / 1000.0).put("score", p.journeyScore).put("kind", p.journeyKind)
            .put("ts", System.currentTimeMillis()).put("arrived", arrived)
        val history = JSONArray().put(trip)
        val old = try { JSONArray(p.journeyHistory) } catch (e: Exception) { JSONArray() }
        for (i in 0 until minOf(old.length(), 19)) history.put(old.get(i))
        p.journeyHistory = history.toString()
        p.lastTrip = trip.toString()
        if (arrived) p.showSafe = true
        if (arrived) {
            val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            val numbers = p.contacts.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val name = p.name.ifBlank { "TrackHER user" }
            Thread { AlertManager.sendSms(ctx.applicationContext, numbers,
                "TrackHER: $name reached ${p.journeyDest} safely at $time.") }.start()
        }
    }

    /** Called every 5 s by TrackerService with her current position. */
    fun tick(ctx: Context, loc: Location, zone: Zone?) {
        val p = Prefs(ctx)
        if (!p.journeyActive) return
        val dLat = p.journeyDestLat.toDoubleOrNull() ?: return
        val dLon = p.journeyDestLon.toDoubleOrNull() ?: return
        val res = FloatArray(1)
        Location.distanceBetween(loc.latitude, loc.longitude, dLat, dLon, res)
        if (res[0] <= ARRIVE_M) { end(ctx, arrived = true); return }

        val now = System.currentTimeMillis()
        if (!p.journeyOverdueAsked && now > p.journeyEta + OVERDUE_MS) {
            p.journeyOverdueAsked = true
            AlertManager.requestCheckIn(ctx, "no_reply")          // T13
        }
        if (now - lastDeviationAt > 5 * 60_000L && distanceToRoute(p.journeyRoute, loc) > DEVIATION_M) {
            lastDeviationAt = now
            RiskEngine.add(ctx, "route deviation", 20, zone)       // T12
        }
    }

    private fun distanceToRoute(routeJson: String, loc: Location): Double {
        val arr = try { JSONArray(routeJson) } catch (e: Exception) { return 0.0 }
        if (arr.length() < 2) return 0.0
        val kx = 111_320.0 * cos(Math.toRadians(loc.latitude)); val ky = 110_540.0
        var best = Double.MAX_VALUE
        for (i in 0 until arr.length() - 1) {
            val a = arr.getJSONArray(i); val b = arr.getJSONArray(i + 1)
            val px = (loc.longitude - a.getDouble(1)) * kx; val py = (loc.latitude - a.getDouble(0)) * ky
            val bx = (b.getDouble(1) - a.getDouble(1)) * kx; val by = (b.getDouble(0) - a.getDouble(0)) * ky
            val l2 = bx * bx + by * by
            val t = if (l2 == 0.0) 0.0 else ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(px - t * bx, py - t * by))
        }
        return best
    }

    fun routeCoords(ctx: Context): List<Pair<Double, Double>> = try {
        val arr = JSONArray(Prefs(ctx).journeyRoute)
        (0 until arr.length()).map { arr.getJSONArray(it).let { p -> Pair(p.getDouble(0), p.getDouble(1)) } }
    } catch (e: Exception) { emptyList() }
}
