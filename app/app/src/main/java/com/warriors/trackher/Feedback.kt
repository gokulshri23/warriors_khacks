package com.warriors.trackher

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/**
 * After she leaves a Caution / High-Risk street (and no alert is active), ask once:
 * "How safe did that street feel?"  😊 / 😐 / 😟   (one tap, from the notification)
 * The answer builds real Day / Evening / Night data for the city map.
 */
object RatingPrompt {
    private const val CHANNEL = "trackher_rating"
    private const val NOTIF_ID = 3

    fun show(context: Context, lat: Double, lon: Double) {
        val ctx = context.applicationContext
        if (Prefs(ctx).alertStage > 0) return   // never during an emergency
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "TrackHER street rating",
            NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
        fun action(rating: Int, label: String): NotificationCompat.Action {
            val i = Intent(ctx, RatingReceiver::class.java)
                .putExtra("rating", rating).putExtra("lat", lat).putExtra("lon", lon)
            val pi = PendingIntent.getBroadcast(ctx, 100 + rating, i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Action(0, label, pi)
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("How safe did that street feel?")
            .setContentText("One tap helps make the city map better. Anonymous.")
            .addAction(action(3, "😊 Safe"))
            .addAction(action(2, "😐 Okay"))
            .addAction(action(1, "😟 Unsafe"))
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    fun dismiss(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
}

class RatingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val body = JSONObject()
            .put("lat", intent.getDoubleExtra("lat", 0.0))
            .put("lon", intent.getDoubleExtra("lon", 0.0))
            .put("rating", intent.getIntExtra("rating", 2))
            .toString()
        AlertManager.postLater(context, "/api/ratings", body)
        RatingPrompt.dismiss(context)
    }
}
