package com.f300.aiptt

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Named, prioritized workers shared by capture, recognition and playback. */
internal object VoiceThreads {
    fun single(name: String, priority: Int): ExecutorService = Executors.newSingleThreadExecutor { task ->
        thread(name, priority) { task.run() }
    }

    fun thread(name: String, priority: Int, body: () -> Unit): Thread = Thread({
        Process.setThreadPriority(priority)
        body()
    }, name)
}
