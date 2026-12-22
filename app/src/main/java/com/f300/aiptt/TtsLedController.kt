package com.f300.aiptt

import android.os.SystemClock
import java.io.File

/**
 * Writes TTS-reactive RGB frames for the root LED companion daemon.
 *
 * The app never touches sysfs: it only writes a tiny state file inside its private files dir
 * (`r,g,b,seq\n` at ~25 Hz while speaking, or `idle\n`). The Magisk LED helper (`f300_shengtan_led`)
 * polls that file as root and writes `/sys/class/leds/{red,green,blue}/brightness`. If the helper
 * is not installed (or the app runs on a non-root device) the file is simply ignored and TTS is
 * unaffected. The daemon restores the original green indicator when it sees `idle` or when the
 * sequence stops changing for ~2.4 s (app killed mid-speech).
 *
 * A dedicated daemon thread drives the 25 Hz frames rather than a main-Looper Handler: the
 * settings voice preview runs SpeechPlayer.speak on the UI thread, and the LED must keep moving
 * even while that call is blocked synthesizing/playing.
 */
internal class TtsLedController(
    private val stateFile: File,
    private val enabled: () -> Boolean,
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val lock = Any()
    private val rhythm = TtsLedRhythm()
    @Volatile private var active = false
    private var generation = 0
    private var worker: Thread? = null
    private var startedAt = 0L
    @Volatile private var lastEnergy = 0f
    @Volatile private var lastEnergyAt = 0L

    fun start() {
        synchronized(lock) {
            stopWorkerLocked()
            if (!enabled()) {
                writeLocked("idle")
                return
            }
            rhythm.reset()
            startedAt = now()
            lastEnergy = 0f
            lastEnergyAt = 0L
            active = true
            val myGeneration = ++generation
            worker = Thread({ runFrames(myGeneration) }, "f300-tts-led").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun runFrames(myGeneration: Int) {
        var sequence = 0L
        while (true) {
            synchronized(lock) {
                if (!active || generation != myGeneration) return
                val t = now()
                val elapsed = (t - startedAt).coerceAtLeast(0L)
                // If TTS progress stops arriving (e.g. engine stall), let the light fall to its dim
                // breathing colour instead of freezing at the last syllable's brightness.
                val energy = if (lastEnergyAt > 0L && t - lastEnergyAt <= ENERGY_STALE_MS) lastEnergy else 0f
                val color = rhythm.frame(elapsed, energy)
                writeLocked("${color.r},${color.g},${color.b},${++sequence}")
            }
            try {
                Thread.sleep(FRAME_MS)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    fun onProgress(rms: Float) {
        if (!active) return
        lastEnergy = rms.coerceIn(0f, 1f)
        lastEnergyAt = now()
    }

    /** Ends the effect and asks the root daemon to restore the original green indicator. */
    fun idle() {
        synchronized(lock) {
            stopWorkerLocked()
            writeLocked("idle")
        }
    }

    fun release() = idle()

    private fun stopWorkerLocked() {
        active = false
        generation++
        rhythm.reset()
        worker = null
    }

    private fun writeLocked(value: String) {
        try {
            stateFile.parentFile?.mkdirs()
            stateFile.writeText("$value\n")
        } catch (_: Throwable) {
            // LED is best-effort decoration; never let a storage failure affect TTS.
        }
    }

    companion object {
        const val FRAME_MS = 40L
        const val ENERGY_STALE_MS = 450L
        const val STATE_FILE = "led_state"
    }
}
