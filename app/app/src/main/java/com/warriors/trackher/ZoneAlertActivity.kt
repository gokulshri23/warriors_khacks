package com.warriors.trackher

import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Full-screen warning shown the moment she walks into a High-Risk street. Closes itself after 12 s. */
class ZoneAlertActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        val street = intent.getStringExtra("street").orEmpty().ifBlank { "This street" }
        try {
            getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1))
        } catch (_: Exception) {}
        setContent { MaterialTheme { WarningScreen(street) { finish() } } }
    }

    @Composable
    private fun WarningScreen(street: String, onDone: () -> Unit) {
        LaunchedEffect(Unit) { delay(12_000); onDone() }
        Box(
            Modifier.fillMaxSize().background(Color(0xFF0B1426)).padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(18.dp)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(72.dp).background(Color(0xFFFDE2E2), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("!", color = Color(0xFFDC2626), fontSize = 40.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.height(14.dp))
                Text("High-Risk street", color = Color(0xFFDC2626), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("$street is High-Risk at this hour (${ZoneMap.bandName()}).",
                    color = Color(0xFF0F172A), fontSize = 17.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Column(
                    Modifier.fillMaxWidth().background(Color(0xFFF1F5F9), RoundedCornerShape(12.dp)).padding(14.dp)
                ) {
                    Text("TrackHER is watching closely:", color = Color(0xFF0F172A), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("• Check-in with the control room every 20 s", color = Color(0xFF334155), fontSize = 15.sp)
                    Text("• Scream and struggle detection is on", color = Color(0xFF334155), fontSize = 15.sp)
                    Text("• Press power 4 times for a silent alert", color = Color(0xFF334155), fontSize = 15.sp)
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onDone,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0B2545))
                ) { Text("OK, I'm alert", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}
