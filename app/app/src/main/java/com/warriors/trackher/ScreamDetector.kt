package com.warriors.trackher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-device scream detection with Google's YAMNet sound model (T8).
 * - Runs only in High-Risk zones, and in Caution / Unverified zones in the evening and at night.
 * - Listens in ~1-second windows, entirely on the phone: audio is never saved or sent anywhere.
 * - Needs 2 positive windows in a row (about 1 second of screaming) before adding +40 Risk Points.
 */
class ScreamDetector(private val ctx: Context, private val onScream: () -> Unit) {

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val WINDOW = 15_600          // YAMNet input: 0.975 s of audio
        private const val HOP = 7_800              // new audio per check (~0.49 s)
        const val THRESHOLD = 0.30f
        // YAMNet class numbers (from yamnet_label_list.txt)
        private const val SHOUT = 6
        private const val YELL = 9
        private const val SCREAMING = 11
    }

    private val prefs = Prefs(ctx)
    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning get() = running

    fun start() {
        if (running) return
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            prefs.micReadout = "Mic: permission not given (allow Microphone for TrackHer)"
            return
        }
        running = true
        thread = Thread({ loop() }, "TrackHER-scream").apply { start() }
    }

    fun stop() {
        running = false
        thread = null
        prefs.micReadout = "Mic: off (only listens in risky zones)"
    }

    private fun loadModel(): ByteBuffer {
        val bytes = ctx.assets.open("yamnet.tflite").use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            rewind()
        }
    }

    private val labels: List<String> by lazy {
        try { ctx.assets.open("yamnet_labels.txt").bufferedReader().readLines() } catch (e: Exception) { emptyList() }
    }

    private fun loop() {
        val interpreter = try {
            Interpreter(loadModel())
        } catch (e: Exception) {
            prefs.micReadout = "Mic: AI model failed to load (${e.message})"
            running = false
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT)
        val recorder = try {
            @Suppress("MissingPermission")
            AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE * 2))
        } catch (e: Exception) {
            prefs.micReadout = "Mic: could not open microphone (${e.message})"
            interpreter.close()
            running = false
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            prefs.micReadout = "Mic: microphone busy or blocked"
            recorder.release()
            interpreter.close()
            running = false
            return
        }

        val window = FloatArray(WINDOW)
        val chunk = ShortArray(HOP)
        val output = Array(1) { FloatArray(521) }
        var filled = 0
        var positives = 0
        var lastHit = 0L
        var lastReadout = 0L
        var bestRecent = 0f

        try {
            recorder.startRecording()
            while (running) {
                var read = 0
                while (read < HOP && running) {
                    val n = recorder.read(chunk, read, HOP - read)
                    if (n <= 0) break
                    read += n
                }
                if (!running || read < HOP) continue
                // slide the window: drop the oldest half, add the newest half
                System.arraycopy(window, HOP, window, 0, WINDOW - HOP)
                for (i in 0 until HOP) window[WINDOW - HOP + i] = chunk[i] / 32768f
                filled += HOP
                if (filled < WINDOW) continue

                interpreter.run(window, output)
                val s = output[0]
                // what the AI hears most right now (for testing / demo)
                var top = 0
                for (i in s.indices) if (s[i] > s[top]) top = i
                var sumSq = 0.0
                for (i in 0 until HOP) sumSq += (chunk[i] / 32768.0) * (chunk[i] / 32768.0)
                val level = Math.sqrt(sumSq / HOP)
                val hearing = "${labels.getOrElse(top) { "sound #$top" }} ${"%.2f".format(s[top])}"
                val score = maxOf(s[SCREAMING], s[YELL], s[SHOUT] * 0.8f)
                if (score > bestRecent) bestRecent = score
                positives = if (score >= THRESHOLD) positives + 1 else 0

                val now = System.currentTimeMillis()
                if (positives >= 2 && now - lastHit > 20_000) {
                    lastHit = now
                    positives = 0
                    prefs.micReadout = "Mic (on-device AI): SCREAM detected (score ${"%.2f".format(score)})"
                    lastReadout = now
                    onScream()
                } else if (now - lastReadout > 1_000) {
                    prefs.micReadout = "Mic (on-device AI): hearing $hearing · loudness ${"%.3f".format(level)} · " +
                        "scream score ${"%.2f".format(bestRecent)} (needs ${"%.2f".format(THRESHOLD)} twice) · audio never saved"
                    bestRecent = 0f
                    lastReadout = now
                }
            }
        } catch (e: Exception) {
            prefs.micReadout = "Mic error: ${e.message}"
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
            interpreter.close()
            running = false
        }
    }
}
