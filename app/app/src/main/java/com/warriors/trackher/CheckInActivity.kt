package com.warriors.trackher

import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * "Are you OK?" screen. Vibrates only (no sound), 20-second countdown.
 * Normal PIN and duress PIN show EXACTLY the same "Cancelled" screen,
 * so an attacker watching cannot tell the difference.
 */
class CheckInActivity : ComponentActivity() {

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
        setContent { MaterialTheme { CheckInScreen(onDone = { finish() }) } }
    }

    @Composable
    private fun CheckInScreen(onDone: () -> Unit) {
        val prefs = remember { Prefs(this) }
        var pin by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var cancelledShown by remember { mutableStateOf(false) }
        var secondsLeft by remember { mutableIntStateOf(AlertManager.CHECK_IN_SECONDS) }

        BackHandler { /* back button does nothing: an attacker can't dismiss it */ }

        // Countdown + rising vibration. When time runs out, AlertManager raises Stage 1 itself.
        LaunchedEffect(Unit) {
            val vibrator = getSystemService(Vibrator::class.java)
            while (true) {
                val left = ((AlertManager.checkInDeadline - System.currentTimeMillis()) / 1000).toInt()
                if (AlertManager.checkInDeadline == 0L || left <= 0) {
                    if (!cancelledShown) onDone()
                    break
                }
                secondsLeft = left
                val strength = (60 + (AlertManager.CHECK_IN_SECONDS - left) * 10).coerceAtMost(255)
                vibrator?.vibrate(VibrationEffect.createOneShot(250, strength))
                delay(1000)
            }
        }

        LaunchedEffect(cancelledShown) {
            if (cancelledShown) { delay(1500); onDone() }
        }

        val normal = prefs.normalPin.ifBlank { "1234" }
        val duress = prefs.duressPin.ifBlank { "9999" }

        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xFF1E1B4B)).padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (cancelledShown) {
                Text("Cancelled ✓", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                return@Column
            }
            Text("Are you OK?", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
            Text("நீங்கள் நலமா?", color = Color(0xFFC4B5FD), fontSize = 20.sp)
            Spacer(Modifier.height(16.dp))
            Text("$secondsLeft", color = Color(0xFFFBBF24), fontSize = 64.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 6) pin = it.filter(Char::isDigit) },
                label = { Text("Enter PIN to cancel") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                when (pin) {
                    normal -> {
                        cancelledShown = true
                        AlertManager.checkInResult(this@CheckInActivity, AlertManager.Result.NORMAL_PIN)
                    }
                    duress -> {
                        cancelledShown = true   // looks identical on purpose
                        AlertManager.checkInResult(this@CheckInActivity, AlertManager.Result.DURESS_PIN)
                    }
                    else -> { message = "Wrong PIN"; pin = "" }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("I'm OK", fontSize = 18.sp) }
            if (message.isNotEmpty()) Text(message, color = Color(0xFFFCA5A5))
        }
    }
}
