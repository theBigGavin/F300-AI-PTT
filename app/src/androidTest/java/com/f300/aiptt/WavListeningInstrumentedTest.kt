package com.f300.aiptt

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Explicit, argument-driven WAV audition helper for physical-device listening checks. */
@RunWith(AndroidJUnit4::class)
class WavListeningInstrumentedTest {
    @Test
    fun playRequestedSamples() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Pass -e play 1 to audition WAV files", arguments.getString("play") == "1")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = arguments.getString("directory") ?: "benchmark/listen"
        val count = arguments.getString("count")?.toIntOrNull()?.coerceIn(1, 20) ?: 3
        TtsBenchmarkAudio.playSaved(File(target.getExternalFilesDir(null), directory), count)
    }
}
