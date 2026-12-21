package com.f300.aiptt

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression for the production TTS request lifecycle:
 * - cancelling a request while its worker is still synthesising must not wedge the single service executor;
 * - a cancelled request id must not poison a fresh TtsClient in the same process;
 * - the next request after cancellation must still deliver audio and finish.
 */
@RunWith(AndroidJUnit4::class)
class TtsCancellationInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun newReadyClient(): TtsClient {
        val client = TtsClient(context)
        val deadline = SystemClock.elapsedRealtime() + 120_000
        while (SystemClock.elapsedRealtime() < deadline && client.status() != "ready") Thread.sleep(100)
        assertTrue("TTS service did not become ready: ${client.status()}", client.status() == "ready")
        return client
    }

    private fun runAndWait(
        label: String,
        timeoutMs: Long,
        block: () -> Unit,
    ): Pair<Throwable?, Long> {
        val failure = AtomicReference<Throwable?>()
        val finished = CountDownLatch(1)
        val startedAt = SystemClock.elapsedRealtime()
        val thread = Thread({
            try {
                block()
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                finished.countDown()
            }
        }, "tts-regression-$label")
        thread.start()
        assertTrue("$label did not finish within ${timeoutMs + 5_000} ms", finished.await(timeoutMs + 5_000, TimeUnit.MILLISECONDS))
        thread.join(2_000)
        assertFalse("$label thread did not exit", thread.isAlive)
        return failure.get() to (SystemClock.elapsedRealtime() - startedAt)
    }

    @Test
    fun cancelDuringLongReplyThenNextRequestStillCompletes() {
        val client = newReadyClient()
        try {
            // >180 chars of pure Chinese enters the multi-window path. Its first chunk (a cached
            // filler) arrives quickly while the Matcha worker is still synthesising the first
            // real window, which is exactly the interruption window that used to wedge :tts.
            val firstChunks = AtomicInteger()
            val (cancelFailure, cancelMs) = runAndWait("cancel-long", 60_000) {
                client.generate(LONG_ZH, 1.0f, isActive = { firstChunks.get() < 1 }, timeoutMs = 60_000) {
                    firstChunks.incrementAndGet()
                }
            }
            assertTrue("cancelled request should have received at least one chunk", firstChunks.get() >= 1)
            assertTrue("cancelled request should end as PlaybackCancelled, got $cancelFailure", cancelFailure is PlaybackCancelled)
            assertTrue("cancel did not return promptly: ${cancelMs}ms", cancelMs < 20_000)

            val nextChunks = AtomicInteger()
            val (nextFailure, nextMs) = runAndWait("next-after-cancel", 60_000) {
                client.generate("你好，请确认取消后仍能正常播报。", 1.0f, { true }, timeoutMs = 60_000) {
                    nextChunks.incrementAndGet()
                }
            }
            assertNull("next request after cancel failed: $nextFailure", nextFailure)
            assertTrue("next request produced no audio chunks", nextChunks.get() > 0)
            assertTrue("next request took unexpectedly long: ${nextMs}ms", nextMs < 60_000)
        } finally {
            client.close()
        }
    }

    @Test
    fun cancelledTokenDoesNotPoisonFreshClient() {
        val first = newReadyClient()
        try {
            val firstChunks = AtomicInteger()
            val (cancelFailure, _) = runAndWait("cancel-first-client", 60_000) {
                first.generate(LONG_ZH, 1.0f, isActive = { firstChunks.get() < 1 }, timeoutMs = 60_000) {
                    firstChunks.incrementAndGet()
                }
            }
            assertTrue("first request was not cancelled: $cancelFailure", cancelFailure is PlaybackCancelled)
            assertTrue("first request received no audio before cancellation", firstChunks.get() >= 1)
        } finally {
            first.close()
        }

        // A fresh Activity/Settings TtsClient starts with a new request id. Before the fix every
        // client started at 1, so this first request collided with the cancelled id and was
        // silently swallowed until its timeout.
        val second = newReadyClient()
        try {
            val chunks = AtomicInteger()
            val (failure, elapsedMs) = runAndWait("fresh-client", 60_000) {
                second.generate("你好，世界。", 1.0f, { true }, timeoutMs = 60_000) {
                    chunks.incrementAndGet()
                }
            }
            assertNull("fresh client request failed: $failure", failure)
            assertTrue("fresh client received no audio", chunks.get() > 0)
            assertTrue("fresh client request took unexpectedly long: ${elapsedMs}ms", elapsedMs < 60_000)
        } finally {
            second.close()
        }
    }

    private companion object {
        // Pure Chinese, 12 clauses and >180 characters: forces splitChinese + multi-window worker.
        private val LONG_ZH = buildString {
            repeat(12) { index ->
                append("这是第${index + 1}段用于验证取消与打断之后语音服务仍能继续工作的测试文本，")
                append("请保持耐心并核对草稿内容。")
            }
        }
    }
}
