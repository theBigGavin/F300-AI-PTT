package com.f300.aiptt

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/** Shared device evidence helpers for the P2a/P2b production-seam verification. */
internal object PiperStreamingP2Support {
    /** Same 13 evaluation sentences as the P1 probe; production PiperEnglishFrontend does the IDs. */
    val EVALUATION_TEXTS: LinkedHashMap<String, String> = linkedMapOf(
        "en_weather" to "The weather is nice today.",
        "en_hello" to "Hello, welcome to SHENGTAN, this is an offline English test.",
        "en_digits" to "Please call 2435 3190 between 8:30 and 5:45.",
        "en_date" to "The meeting is on December 20, 2026 at 10:15 in the morning.",
        "en_question" to "Is the train leaving now?",
        "en_medicine" to "Could you please remind me to take my medicine after dinner?",
        "en_pharmacy" to "The pharmacy closes at nine o'clock on Sunday.",
        "en_science" to "Photosynthesis converts light energy into chemical energy.",
        "en_seashells" to "She sells seashells by the seashore.",
        "en_hospital" to "Do you know where the nearest hospital is?",
        "en_forecast" to "The temperature will drop below freezing tonight, so please stay indoors.",
        "en_storm" to "Although the storm had passed, the sailors remained cautious because the harbor lights were still flickering in the fog.",
        "en_fox" to "The quick brown fox jumps over the lazy dog.",
    )

    const val WEATHER = "The weather is nice today."
    const val STORM =
        "Although the storm had passed, the sailors remained cautious because the harbor lights were still flickering in the fog."
    /**
     * Fits production's 80-character English utterance window. With the production compact
     * frontend it encodes to 321 frames in the first device run, exercising the real two-chunk
     * a12 path (the longer storm sentence is split into two production utterances instead).
     */
    val TWO_CHUNK: String = EVALUATION_TEXTS.getValue("en_hello")
    const val MIXED = "你好。The weather is nice today."

    class Evidence(context: Context, tag: String) {
        val dir: File = File(context.getExternalFilesDir(null), "p2-evidence/$tag").apply {
            deleteRecursively()
            mkdirs()
        }
        val root = JSONObject().put("schema", "f300.piper-streaming-p2/1").put("tag", tag)
        val checks = JSONArray()

        fun check(name: String, condition: Boolean, detail: String = "") {
            checks.put(JSONObject().put("name", name).put("passed", condition).put("detail", detail))
            check(condition) { "$name${if (detail.isEmpty()) "" else ": $detail"}" }
        }

        fun write(name: String = "result.json") {
            root.put("checks", checks)
            File(dir, name).writeText(root.toString(2) + "\n")
        }
    }

    fun waitReady(client: TtsClient, timeoutMs: Long = 180_000L) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!client.isReady() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
        check(client.isReady()) { "TTS service not ready: ${client.status()}" }
    }

    fun diagnostics(client: TtsClient): JSONObject = JSONObject(client.piperStreamingDiagnostics())

    fun metrics(outcome: JSONObject): JSONObject? = outcome.optJSONObject("metrics")

    fun lastOutcome(diag: JSONObject): JSONObject? = diag.optJSONObject("lastOutcome")

    data class TimedShorts(val atMs: Long, val samples: ShortArray)
    data class TimedFloats(val atMs: Long, val samples: FloatArray)
    data class TimedPcm16(val atMs: Long, val samples: ShortArray, val raw: Boolean)

    data class CapturedReply(
        val startedAtMs: Long,
        val raw: List<TimedShorts>,
        val floats: List<TimedFloats>,
        val timeline: List<TimedPcm16>,
    ) {
        val rawSamples: ShortArray get() = concatShort(raw.map { it.samples })
        val floatSamples: FloatArray get() = concatFloat(floats.map { it.samples })
        /** Exact final PCM16 in callback order: raw candidate chunks plus prepared float fallback. */
        val finalPcm16: ShortArray get() = concatShort(timeline.map { it.samples })
    }

    fun captureReply(client: TtsClient, text: String, speed: Float = 1.0f, timeoutMs: Long = 180_000L): CapturedReply {
        val started = SystemClock.elapsedRealtime()
        val raw = Collections.synchronizedList(mutableListOf<TimedShorts>())
        val floats = Collections.synchronizedList(mutableListOf<TimedFloats>())
        val timeline = Collections.synchronizedList(mutableListOf<TimedPcm16>())
        client.generateMixed(
            text,
            speed,
            { true },
            timeoutMs,
            onChunk = { samples ->
                val at = SystemClock.elapsedRealtime() - started
                val copy = samples.copyOf()
                floats.add(TimedFloats(at, copy))
                timeline.add(TimedPcm16(at, PcmPlayback.prepare(copy, 16_000), raw = false))
            },
            onPcm16 = { pcm ->
                val at = SystemClock.elapsedRealtime() - started
                val copy = pcm.copyOf()
                raw.add(TimedShorts(at, copy))
                timeline.add(TimedPcm16(at, copy, raw = true))
            },
        )
        return CapturedReply(started, raw.toList(), floats.toList(), timeline.toList())
    }

    data class PlaybackResult(
        val outcome: String,
        val timings: List<StreamChunkTiming>,
        val rawChunks: List<ShortArray>,
        val startedAtMs: Long,
        val firstAudioAtMs: Long,
        val stopRequestedAtMs: Long,
        val finishedAtMs: Long,
    ) {
        val rawSamples: ShortArray get() = concatShort(rawChunks)
        val finalUnderruns: Int get() = timings.lastOrNull()?.underrunsAfterWrite ?: -1
    }

    fun play(
        client: TtsClient,
        text: String,
        stopAfterStartMs: Long? = null,
        startTimeoutMs: Long = 90_000L,
        finishTimeoutMs: Long = 120_000L,
    ): PlaybackResult {
        val finished = CountDownLatch(1)
        val started = CountDownLatch(1)
        val outcome = AtomicReference("pending")
        val timings = Collections.synchronizedList(mutableListOf<StreamChunkTiming>())
        val raw = Collections.synchronizedList(mutableListOf<ShortArray>())
        val player = SpeechPlayer { started.countDown() }
        player.onStreamChunk = { timings.add(it) }
        player.onRawPcm16 = { raw.add(it.copyOf()) }
        val startedAt = SystemClock.elapsedRealtime()
        try {
            player.speak(
                client,
                text,
                { completed -> outcome.set("finished:$completed"); finished.countDown() },
                { error -> outcome.set("error:$error"); finished.countDown() },
            )
            val startDeadline = SystemClock.elapsedRealtime() + startTimeoutMs
            while (!started.await(50, TimeUnit.MILLISECONDS)) {
                if (finished.count == 0L) break
                if (SystemClock.elapsedRealtime() > startDeadline) {
                    player.stop()
                    throw AssertionError("playback did not start; outcome=${outcome.get()}")
                }
            }
            val startedObserved = started.count == 0L
            val firstAudioAt = if (startedObserved) SystemClock.elapsedRealtime() - startedAt else -1L
            var stopRequestedAt = -1L
            if (stopAfterStartMs != null) {
                if (!startedObserved) throw AssertionError("cannot stop before playback started; outcome=${outcome.get()}")
                Thread.sleep(stopAfterStartMs)
                stopRequestedAt = SystemClock.elapsedRealtime() - startedAt
                player.stop()
            }
            if (!finished.await(finishTimeoutMs, TimeUnit.MILLISECONDS)) {
                throw AssertionError("playback callback timed out; outcome=${outcome.get()}")
            }
            return PlaybackResult(
                outcome.get(),
                synchronized(timings) { timings.toList() },
                synchronized(raw) { raw.map { it.copyOf() } },
                startedAt,
                firstAudioAt,
                stopRequestedAt,
                SystemClock.elapsedRealtime() - startedAt,
            )
        } finally {
            player.release()
        }
    }

    fun writePcm16Wav(file: File, samples: ShortArray, sampleRate: Int = 16_000) {
        val dataBytes = samples.size * 2
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            fun le32(value: Int) {
                out.write(value and 0xff); out.write((value shr 8) and 0xff)
                out.write((value shr 16) and 0xff); out.write((value shr 24) and 0xff)
            }
            fun le16(value: Int) { out.write(value and 0xff); out.write((value shr 8) and 0xff) }
            out.writeBytes("RIFF"); le32(36 + dataBytes); out.writeBytes("WAVE")
            out.writeBytes("fmt "); le32(16); le16(1); le16(1); le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
            out.writeBytes("data"); le32(dataBytes)
            for (sample in samples) le16(sample.toInt())
        }
    }

    fun concatShort(chunks: List<ShortArray>): ShortArray {
        val total = chunks.sumOf { it.size }
        val out = ShortArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    fun concatFloat(chunks: List<FloatArray>): FloatArray {
        val total = chunks.sumOf { it.size }
        val out = FloatArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }

    fun rmsShort(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) {
            val value = sample / 32768.0
            sum += value * value
        }
        return sqrt(sum / samples.size)
    }

    fun peakShort(samples: ShortArray): Int = samples.maxOfOrNull { kotlin.math.abs(it.toInt()) } ?: 0

    fun rmsFloat(samples: FloatArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample.toDouble()
        return sqrt(sum / samples.size)
    }

    fun timingJson(t: StreamChunkTiming, startedAtMs: Long): JSONObject = JSONObject()
        .put("index", t.index)
        .put("samples", t.samples)
        .put("audioDurationMs", t.samples * 1000L / t.sampleRate)
        .put("arrivalMs", t.synthesizedAtMs - startedAtMs)
        .put("writeStartedMs", t.writeStartedAtMs - startedAtMs)
        .put("writesFinishedMs", t.writesFinishedAtMs - startedAtMs)
        .put("bufferedFramesBeforeWrite", t.bufferedFramesBeforeWrite)
        .put("starvedBeforeWrite", t.starvedBeforeWrite)
        .put("rawPcm16", t.rawPcm16)
        .put("underrunsBeforeWrite", t.underrunsBeforeWrite)
        .put("underrunsAfterWrite", t.underrunsAfterWrite)
}
