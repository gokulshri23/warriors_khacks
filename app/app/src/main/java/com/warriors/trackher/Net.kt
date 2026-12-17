package com.warriors.trackher

import java.net.HttpURLConnection

/** Login token for the TrackHER server (set after phone + OTP login). */
object Net {
    @Volatile var token: String = ""

    fun auth(conn: HttpURLConnection) {
        if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
    }
}
