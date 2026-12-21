package com.f300.aiptt.piperstream.probe;

import android.app.Activity;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.TextView;

import com.f300.aiptt.piperstream.PiperStreamingController;
import com.f300.aiptt.piperstream.PiperStreamingNative;
import com.f300.aiptt.piperstream.SynthMetrics;
import com.f300.aiptt.piperstream.ThermalGovernor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Isolated instrumentation harness for the P1 Piper streaming JNI prototype.
 * It is packaged in a separate experimental APK and never edits production app state.
 */
public final class ProbeActivity extends Activity {
    private static final String TAG = "F300PiperP1";
    private static final long WAIT_SECONDS = 180L;

    private File root;
    private File evidenceDir;
    private String mode;
    private String tag;
    private int reps;
    private PrintWriter progress;
    private PowerManager.WakeLock wakeLock;
    private final JSONObject checks = new JSONObject();
    private boolean checksOk = true;
    private final long processStartedMs = SystemClock.elapsedRealtime();
    private final Map<Long, Long> submitNanos = new ConcurrentHashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        root = getExternalFilesDir(null);
        if (root == null) root = getFilesDir();
        mode = getIntent().getStringExtra("mode");
        if (mode == null || mode.isEmpty()) mode = "smoke";
        tag = getIntent().getStringExtra("tag");
        if (tag == null || tag.isEmpty()) tag = mode;
        reps = getIntent().getIntExtra("reps", 3);
        evidenceDir = new File(root, "evidence/" + tag);
        if (!evidenceDir.mkdirs() && !evidenceDir.isDirectory()) {
            throw new IllegalStateException("cannot create evidence dir " + evidenceDir);
        }
        final TextView view = new TextView(this);
        view.setTextSize(18f);
        view.setPadding(32, 32, 32, 32);
        view.setText("Piper JNI P1 probe: " + tag + "\nrunning...");
        setContentView(view);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (power != null) {
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "piperstream:probe");
            wakeLock.acquire(45L * 60L * 1000L);
        }
        try {
            progress = new PrintWriter(new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(new File(evidenceDir, "progress.log")), StandardCharsets.UTF_8)), true);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        final Thread runner = new Thread(new Runnable() {
            @Override
            public void run() {
                execute(view);
            }
        }, "f300-piper-p1-probe");
        runner.start();
    }

    private void execute(TextView view) {
        final JSONObject result = new JSONObject();
        boolean ok = false;
        try {
            result.put("schema", "shengtan.piper-jni-p1-probe/1");
            result.put("tag", tag);
            result.put("mode", mode);
            result.put("startedAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date()));
            result.put("androidApi", android.os.Build.VERSION.SDK_INT);
            result.put("device", android.os.Build.MODEL);
            result.put("sampleRate", PiperStreamingNative.SAMPLE_RATE);
            log("START mode=" + mode + " tag=" + tag + " root=" + root);
            if ("parity".equals(mode)) runParity(result);
            else if ("smoke".equals(mode)) runSmoke(result);
            else if ("functional".equals(mode)) runFunctional(result);
            else if ("hot".equals(mode)) runHot(result);
            else throw new IllegalArgumentException("unknown mode " + mode);
            result.put("checks", checks);
            ok = checksOk;
        } catch (Throwable error) {
            ok = false;
            try {
                result.put("fatal", stack(error));
            } catch (Exception ignored) {
            }
            log("FATAL " + stack(error));
        } finally {
            try {
                result.put("ok", ok);
                result.put("finishedAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date()));
                result.put("elapsedSinceProcessStartMs", SystemClock.elapsedRealtime() - processStartedMs);
                writeJson(new File(evidenceDir, "result.json"), result);
            } catch (Throwable error) {
                log("RESULT WRITE FAILED " + stack(error));
            }
            log("DONE ok=" + ok);
            final String text = "Piper JNI P1 probe " + tag + "\nok=" + ok + "\n" + evidenceDir;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    view.setText(text);
                }
            });
            if (progress != null) progress.close();
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        }
    }

    private File encoder() {
        return new File(root, "models/encoder.onnx");
    }

    private File decoder() {
        return new File(root, "models/decoder.onnx");
    }

    private void check(String name, boolean condition) throws Exception {
        checks.put(name, condition);
        if (!condition) checksOk = false;
        log((condition ? "CHECK PASS " : "CHECK FAIL ") + name);
    }

    private void log(String message) {
        if (progress != null) {
            progress.println(String.format(Locale.US, "[%8d ms] %s", SystemClock.elapsedRealtime() - processStartedMs, message));
            progress.flush();
        }
    }

    private static void writeJson(File file, JSONObject value) throws Exception {
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(value.toString(2));
            writer.write('\n');
        }
    }

    private static String stack(Throwable error) {
        final StringWriter out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    private static JSONObject metricsJson(SynthMetrics m) throws Exception {
        if (m == null) return null;
        final JSONObject out = new JSONObject();
        out.put("status", m.status);
        out.put("encoderMs", m.encoderMs);
        out.put("decoderMs", m.decoderMs);
        out.put("totalMs", m.totalMs);
        out.put("frames", m.frames);
        out.put("channels", m.channels);
        out.put("chunksDecoded", m.chunksDecoded);
        out.put("chunksDelivered", m.chunksDelivered);
        out.put("firstChunkDecodeMs", m.firstChunkDecodeMs);
        out.put("firstPcmAtMs", m.firstPcmAtMs);
        out.put("audioSamples", m.audioSamples);
        out.put("gain", m.gain);
        out.put("latentMin", m.latentMin);
        out.put("latentMax", m.latentMax);
        return out;
    }

    private static JSONArray doubles(double[] values) throws Exception {
        final JSONArray array = new JSONArray();
        if (values != null) for (double value : values) array.put(value);
        return array;
    }

    private static JSONObject outcomeJson(PiperStreamingController.Outcome outcome) throws Exception {
        final JSONObject out = new JSONObject();
        out.put("requestId", outcome.requestId);
        out.put("status", outcome.status.name());
        out.put("reason", outcome.reason);
        out.put("elapsedMs", outcome.elapsedMs);
        if (outcome.metrics != null) out.put("metrics", metricsJson(outcome.metrics));
        return out;
    }

    private static JSONObject pcmJson(PcmRecord record) throws Exception {
        final JSONObject out = new JSONObject();
        out.put("requestId", record.requestId);
        out.put("chunkIndex", record.chunkIndex);
        out.put("chunkCount", record.chunkCount);
        out.put("startFrame", record.startFrame);
        out.put("endFrame", record.endFrame);
        out.put("contextFrames", record.contextFrames);
        out.put("samples", record.pcm.length);
        out.put("last", record.last);
        out.put("arrivalMs", record.arrivalMs);
        return out;
    }

    private static final class PcmRecord {
        final long requestId;
        final int chunkIndex;
        final int chunkCount;
        final int startFrame;
        final int endFrame;
        final int contextFrames;
        final boolean last;
        final short[] pcm;
        final double arrivalMs;

        PcmRecord(long requestId, short[] pcm, int chunkIndex, int chunkCount, int startFrame,
                  int endFrame, int contextFrames, boolean last, double arrivalMs) {
            this.requestId = requestId;
            this.pcm = pcm;
            this.chunkIndex = chunkIndex;
            this.chunkCount = chunkCount;
            this.startFrame = startFrame;
            this.endFrame = endFrame;
            this.contextFrames = contextFrames;
            this.last = last;
            this.arrivalMs = arrivalMs;
        }
    }

    private interface PcmHook {
        void onPcm(long requestId, int chunkIndex);
    }

    private final class RecordingListener implements PiperStreamingController.Listener {
        final List<PiperStreamingController.Outcome> outcomes = Collections.synchronizedList(new ArrayList<PiperStreamingController.Outcome>());
        final Map<Long, List<PcmRecord>> chunks = new ConcurrentHashMap<>();
        final Map<Long, CountDownLatch> latches = new ConcurrentHashMap<>();
        volatile PcmHook hook;

        void arm(long id) {
            latches.put(id, new CountDownLatch(1));
            chunks.put(id, Collections.synchronizedList(new ArrayList<PcmRecord>()));
            submitNanos.put(id, System.nanoTime());
        }

        @Override
        public void onPcm(long requestId, short[] pcm, int chunkIndex, int chunkCount, int startFrame,
                          int endFrame, int contextFrames, boolean last) {
            final Long recorded = submitNanos.get(requestId);
            final long submitted = recorded == null ? System.nanoTime() : recorded;
            final double arrival = (System.nanoTime() - submitted) / 1_000_000.0;
            List<PcmRecord> list = chunks.get(requestId);
            if (list == null) {
                list = Collections.synchronizedList(new ArrayList<PcmRecord>());
                chunks.put(requestId, list);
            }
            list.add(new PcmRecord(requestId, pcm, chunkIndex, chunkCount, startFrame, endFrame, contextFrames, last, arrival));
            final PcmHook current = hook;
            if (current != null) current.onPcm(requestId, chunkIndex);
        }

        @Override
        public void onOutcome(PiperStreamingController.Outcome outcome) {
            outcomes.add(outcome);
            final CountDownLatch latch = latches.get(outcome.requestId);
            if (latch != null) latch.countDown();
        }

        PiperStreamingController.Outcome await(long id, long seconds) throws Exception {
            final CountDownLatch latch = latches.get(id);
            if (latch == null) throw new IllegalStateException("id was not armed " + id);
            if (!latch.await(seconds, TimeUnit.SECONDS)) throw new IllegalStateException("timeout waiting for request " + id);
            synchronized (outcomes) {
                for (int i = outcomes.size() - 1; i >= 0; i--) {
                    if (outcomes.get(i).requestId == id) return outcomes.get(i);
                }
            }
            throw new IllegalStateException("missing outcome " + id);
        }

        List<PcmRecord> pcm(long id) {
            final List<PcmRecord> list = chunks.get(id);
            return list == null ? Collections.<PcmRecord>emptyList() : new ArrayList<>(list);
        }
    }

    private static final class FallbackRecorder implements PiperStreamingController.FallbackHandler {
        static final class Call {
            final long id;
            final String reason;
            final long frames;

            Call(long id, String reason, long frames) {
                this.id = id;
                this.reason = reason;
                this.frames = frames;
            }
        }

        final List<Call> calls = Collections.synchronizedList(new ArrayList<Call>());

        @Override
        public boolean generate(long requestId, int[] phonemeIds, float speed, String reason, SynthMetrics metrics) {
            calls.add(new Call(requestId, reason, metrics == null ? -1L : metrics.frames));
            return true;
        }

        Call forId(long id) {
            synchronized (calls) {
                for (Call call : calls) if (call.id == id) return call;
            }
            return null;
        }
    }

    private static final class SwitchableThermalSource implements PiperStreamingController.ThermalSource {
        volatile ThermalGovernor.Reading reading = ThermalGovernor.Reading.valid(45.0, 30.0);

        void set(double cpuC, double batteryC) {
            reading = ThermalGovernor.Reading.valid(cpuC, batteryC);
        }

        @Override
        public ThermalGovernor.Reading read() {
            return reading;
        }
    }

    private static final class PcmStats {
        final int count;
        final double rms;
        final int peak;

        PcmStats(short[] samples) {
            count = samples.length;
            double sum = 0.0;
            int max = 0;
            for (short sample : samples) {
                final double value = sample / 32768.0;
                sum += value * value;
                max = Math.max(max, Math.abs((int) sample));
            }
            rms = count == 0 ? 0.0 : Math.sqrt(sum / count);
            peak = max;
        }
    }

    private static short[] concat(List<PcmRecord> records) {
        int total = 0;
        for (PcmRecord record : records) total += record.pcm.length;
        short[] output = new short[total];
        int offset = 0;
        for (PcmRecord record : records) {
            System.arraycopy(record.pcm, 0, output, offset, record.pcm.length);
            offset += record.pcm.length;
        }
        return output;
    }

    private PiperStreamingController.Outcome runOne(PiperStreamingController controller, RecordingListener listener,
                                                    long id, int[] ids, float speed, int pcmMode, long timeoutSeconds) throws Exception {
        listener.arm(id);
        if (!controller.submit(id, ids, speed, pcmMode)) throw new IllegalStateException("queue rejected " + id);
        return listener.await(id, timeoutSeconds);
    }

    // ---------------------------------------------------------------- parity
    private void runParity(JSONObject result) throws Exception {
        final File rawDir = new File(root, "parity/raw");
        final File expectedDir = new File(root, "parity/expected");
        final File[] files = rawDir.listFiles();
        if (files == null) throw new IllegalStateException("missing parity raw dir " + rawDir);
        Arrays.sort(files);
        final JSONArray rows = new JSONArray();
        int tested = 0;
        for (File rawFile : files) {
            if (!rawFile.getName().endsWith(".wav")) continue;
            final short[] rawPcm = WavIO.read(rawFile);
            final float[] raw = new float[rawPcm.length];
            for (int i = 0; i < raw.length; i++) raw[i] = rawPcm[i] / 32768.0f;
            final short[] actual = PiperStreamingNative.processReference(raw, PiperStreamingNative.SAMPLE_RATE);
            final short[] expected = WavIO.read(new File(expectedDir, rawFile.getName()));
            int differences = 0;
            int maxAbs = 0;
            final int common = Math.min(actual.length, expected.length);
            for (int i = 0; i < common; i++) {
                final int diff = Math.abs((int) actual[i] - (int) expected[i]);
                if (diff != 0) differences++;
                maxAbs = Math.max(maxAbs, diff);
            }
            final JSONObject row = new JSONObject();
            row.put("file", rawFile.getName());
            row.put("samples", actual.length);
            row.put("expectedSamples", expected.length);
            row.put("differentSamples", differences);
            row.put("maxAbsDiffLsb", maxAbs);
            row.put("nativePeak", new PcmStats(actual).peak);
            rows.put(row);
            log("PARITY " + rawFile.getName() + " samples=" + actual.length + " diff=" + differences + " maxAbs=" + maxAbs);
            check("parity_length_" + rawFile.getName(), actual.length == expected.length && actual.length > 0);
            check("parity_within_1_lsb_" + rawFile.getName(), differences == 0 || maxAbs <= 1);
            tested++;
        }
        result.put("rows", rows);
        check("parity_files_tested", tested >= 3);
    }

    // ---------------------------------------------------------------- smoke
    private void runSmoke(JSONObject result) throws Exception {
        final LinkedHashMap<String, int[]> fixtures = loadFixtures();
        final AndroidThermalSource thermal = new AndroidThermalSource(this);
        result.put("thermalBefore", thermal.describe());
        final RecordingListener listener = new RecordingListener();
        final FallbackRecorder fallback = new FallbackRecorder();
        final PiperStreamingController controller = new PiperStreamingController(encoder().getAbsolutePath(),
                decoder().getAbsolutePath(), fixtures.get("en_weather"), thermal, new ThermalGovernor(), 4, listener, fallback);
        try {
            final long initStart = System.nanoTime();
            final double[] warm = controller.preload();
            final double initMs = (System.nanoTime() - initStart) / 1_000_000.0;
            result.put("preloadWallMs", initMs);
            result.put("warmupRaw", doubles(warm));
            result.put("initializationFailure", controller.getInitializationFailure() == null ? JSONObject.NULL
                    : controller.getInitializationFailure().toString());
            check("preload_and_warmup_succeeded", warm != null && warm.length == 9);
            if (warm == null) return;
            log(String.format(Locale.US, "PRELOAD wallMs=%.1f warmTotal=%.1f enc=%.1f dec=%.1f frames=%.0f",
                    initMs, warm[0], warm[1], warm[2], warm[3]));

            // Short sentence, native default streaming mode: one block, whole-utterance gain.
            final JSONObject weather = new JSONObject();
            final PiperStreamingController.Outcome ow = runOne(controller, listener, 101L, fixtures.get("en_weather"), 1.0f,
                    PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            final List<PcmRecord> rw = listener.pcm(101L);
            final short[] weatherPcm = concat(rw);
            WavIO.write(new File(evidenceDir, "en_weather.stream.wav"), weatherPcm, 16000);
            weather.put("outcome", outcomeJson(ow));
            weather.put("chunks", pcmArray(rw));
            final PcmStats ws = new PcmStats(weatherPcm);
            weather.put("pcmRms", ws.rms);
            weather.put("pcmPeak", ws.peak);
            result.put("weatherStreaming", weather);
            check("weather_completed", ow.status == PiperStreamingController.Outcome.Status.COMPLETED);
            check("weather_single_chunk", rw.size() == 1 && rw.get(0).chunkCount == 1 && rw.get(0).chunkIndex == 0);
            check("weather_single_chunk_full_context", rw.size() == 1 && rw.get(0).startFrame == 0
                    && rw.get(0).endFrame == ow.metrics.frames && rw.get(0).contextFrames == ow.metrics.frames);
            check("weather_frames_in_single_block_region", ow.metrics.frames > 0 && ow.metrics.frames <= 272);
            check("weather_pcm_length_matches_latent", weatherPcm.length == ow.metrics.frames * 256);
            check("weather_production_level_target", ws.rms >= 0.125 && ws.rms <= 0.142);
            check("weather_soft_limiter_ceiling", ws.peak <= 27852);
            check("weather_whole_utterance_gain_range", ow.metrics.gain >= 1.0 && ow.metrics.gain <= 2.0);

            // Long sentence, native default streaming mode: first176 + remainder, gain frozen from chunk0.
            final JSONObject stormStream = new JSONObject();
            final PiperStreamingController.Outcome oss = runOne(controller, listener, 102L, fixtures.get("en_storm"), 1.0f,
                    PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            final List<PcmRecord> rss = listener.pcm(102L);
            final short[] stormStreamPcm = concat(rss);
            WavIO.write(new File(evidenceDir, "en_storm.stream.wav"), stormStreamPcm, 16000);
            stormStream.put("outcome", outcomeJson(oss));
            stormStream.put("chunks", pcmArray(rss));
            final PcmStats sss = new PcmStats(stormStreamPcm);
            stormStream.put("pcmRms", sss.rms);
            stormStream.put("pcmPeak", sss.peak);
            stormStream.put("immediatePlaybackGapMs", immediateGapMs(rss));
            result.put("stormStreaming", stormStream);
            check("storm_stream_completed", oss.status == PiperStreamingController.Outcome.Status.COMPLETED);
            check("storm_stream_two_chunks", rss.size() == 2 && oss.metrics.chunksDecoded == 2 && oss.metrics.frames > 272);
            check("storm_stream_first_route", rss.size() == 2 && rss.get(0).startFrame == 0 && rss.get(0).endFrame == 176
                    && rss.get(0).contextFrames == 182);
            if (rss.size() == 2) {
                check("storm_stream_second_route", rss.get(1).startFrame == 176
                        && rss.get(1).endFrame == oss.metrics.frames
                        && rss.get(1).contextFrames == oss.metrics.frames - 170);
                check("storm_stream_chunks_cover_utterance", rss.get(0).pcm.length == 176 * 256
                        && rss.get(1).pcm.length == (oss.metrics.frames - 176) * 256);
                check("storm_stream_first_pcm_before_second_decode_done", oss.metrics.firstPcmAtMs < oss.metrics.totalMs
                        && oss.metrics.firstPcmAtMs < oss.metrics.encoderMs + oss.metrics.decoderMs);
                check("storm_stream_immediate_playback_no_gap", immediateGapMs(rss) <= 0.0);
            }
            check("storm_stream_soft_limiter_ceiling", sss.peak <= 27852);
            check("storm_stream_gain_range", oss.metrics.gain >= 1.0 && oss.metrics.gain <= 2.0);
            check("storm_stream_rms_reasonable", sss.rms >= 0.11 && sss.rms <= 0.15);

            // Same long sentence, reference PCM mode: exact whole-utterance production gain, callback delayed.
            final JSONObject stormRef = new JSONObject();
            final PiperStreamingController.Outcome osr = runOne(controller, listener, 103L, fixtures.get("en_storm"), 1.0f,
                    PiperStreamingNative.MODE_REFERENCE, WAIT_SECONDS);
            final List<PcmRecord> rsr = listener.pcm(103L);
            final short[] stormRefPcm = concat(rsr);
            WavIO.write(new File(evidenceDir, "en_storm.reference.wav"), stormRefPcm, 16000);
            stormRef.put("outcome", outcomeJson(osr));
            stormRef.put("chunks", pcmArray(rsr));
            final PcmStats sr = new PcmStats(stormRefPcm);
            stormRef.put("pcmRms", sr.rms);
            stormRef.put("pcmPeak", sr.peak);
            stormRef.put("immediatePlaybackGapMs", immediateGapMs(rsr));
            result.put("stormReference", stormRef);
            check("storm_reference_completed", osr.status == PiperStreamingController.Outcome.Status.COMPLETED);
            check("storm_reference_two_chunks", rsr.size() == 2 && osr.metrics.chunksDecoded == 2 && osr.metrics.frames > 272);
            check("storm_reference_whole_utterance_level", sr.rms >= 0.125 && sr.rms <= 0.142);
            check("storm_reference_soft_limiter_ceiling", sr.peak <= 27852);
            check("storm_reference_pcm_after_both_decodes", osr.metrics.firstPcmAtMs >= osr.metrics.decoderMs * 0.95);
            log(String.format(Locale.US, "STORM streamGain=%.4f refGain=%.4f streamRms=%.4f refRms=%.4f streamGap=%.2f refFirstPcm=%.1f total=%.1f",
                    oss.metrics.gain, osr.metrics.gain, sss.rms, sr.rms, immediateGapMs(rss), osr.metrics.firstPcmAtMs, osr.metrics.totalMs));

            // Existing compact frontend tables, ported into the isolated harness; native still consumes IDs.
            final FrontendTokens frontend = new FrontendTokens(new File(root, "frontend/tokens.txt"), new File(root, "frontend/english_lexicon.tsv"));
            final String sentence = "The weather is nice today.";
            final List<String> tokens = frontend.tokenize(sentence);
            final int[] ids = frontend.toPhonemeIds(tokens);
            final JSONObject front = new JSONObject();
            front.put("sentence", sentence);
            final StringBuilder tokenText = new StringBuilder();
            for (String token : tokens) tokenText.append(token);
            front.put("tokens", tokenText.toString());
            front.put("ids", new JSONArray(Arrays.toString(ids)));
            final PiperStreamingController.Outcome of = runOne(controller, listener, 104L, ids, 1.0f,
                    PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            final List<PcmRecord> rf = listener.pcm(104L);
            final short[] frontPcm = concat(rf);
            WavIO.write(new File(evidenceDir, "frontend_weather.wav"), frontPcm, 16000);
            front.put("outcome", outcomeJson(of));
            front.put("chunks", pcmArray(rf));
            final PcmStats fs = new PcmStats(frontPcm);
            front.put("pcmRms", fs.rms);
            front.put("pcmPeak", fs.peak);
            result.put("compactFrontendWeather", front);
            check("compact_frontend_sentence_completed", of.status == PiperStreamingController.Outcome.Status.COMPLETED
                    && frontPcm.length > 0);
            check("compact_frontend_soft_limiter_ceiling", fs.peak <= 27852);
            check("smoke_no_unexpected_fallback", fallback.calls.isEmpty());
            result.put("thermalAfter", thermal.describe());
            result.put("initializationMs", initMs);
        } finally {
            controller.close();
        }
    }

    private static JSONArray pcmArray(List<PcmRecord> records) throws Exception {
        final JSONArray array = new JSONArray();
        for (PcmRecord record : records) array.put(pcmJson(record));
        return array;
    }

    /** Total ms by which an immediate-playback consumer would run dry across chunk boundaries. */
    private static double immediateGapMs(List<PcmRecord> records) {
        if (records.isEmpty()) return 0.0;
        final double firstArrival = records.get(0).arrivalMs;
        long availableSamples = 0L;
        double totalGap = 0.0;
        for (int i = 0; i < records.size(); i++) {
            final PcmRecord record = records.get(i);
            final double playedMs = i == 0 ? 0.0 : records.get(i - 1).arrivalMs - firstArrival;
            final double availableMs = availableSamples * 1000.0 / 16000.0;
            final double gap = playedMs - availableMs;
            if (gap > 0.0) totalGap += gap;
            availableSamples += record.pcm.length;
        }
        return totalGap;
    }

    // ---------------------------------------------------------------- functional
    private void runFunctional(JSONObject result) throws Exception {
        final LinkedHashMap<String, int[]> fixtures = loadFixtures();
        final int[] weather = fixtures.get("en_weather");
        final int[] storm = fixtures.get("en_storm");
        final int[] hello = fixtures.get("en_hello");
        final SwitchableThermalSource source = new SwitchableThermalSource();
        final RecordingListener listener = new RecordingListener();
        final FallbackRecorder fallback = new FallbackRecorder();
        final PiperStreamingController controller = new PiperStreamingController(encoder().getAbsolutePath(),
                decoder().getAbsolutePath(), weather, source, new ThermalGovernor(), 2, listener, fallback);
        final PiperStreamingController[] holder = {controller};
        final JSONArray rows = new JSONArray();
        try {
            check("functional_preload", controller.preload() != null);
            final long[] ids = {201, 202, 203, 204, 205, 206, 207, 208, 210, 211, 212, 220, 221};

            // HOT: skip the streaming candidate before native work and use the whole-sentence seam.
            source.set(80.0, 30.0);
            PiperStreamingController.Outcome o = runOne(controller, listener, 201L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("hot_routes_to_fallback", o.status == PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED
                    && "thermal_hot".equals(o.reason) && fallback.forId(201L) != null && listener.pcm(201L).isEmpty());
            source.set(30.0, 25.0);
            o = runOne(controller, listener, 202L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("cooling_with_hysteresis_restores_streaming", o.status == PiperStreamingController.Outcome.Status.COMPLETED
                    && listener.pcm(202L).size() == 1);

            // CRITICAL before start: abort, do not run a slower fallback on an overheated CPU.
            source.set(86.0, 30.0);
            o = runOne(controller, listener, 203L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("critical_aborts_before_start", o.status == PiperStreamingController.Outcome.Status.CANCELLED
                    && "thermal_critical".equals(o.reason) && listener.pcm(203L).isEmpty() && fallback.forId(203L) == null);
            source.set(30.0, 25.0);
            o = runOne(controller, listener, 204L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("recovery_after_critical", o.status == PiperStreamingController.Outcome.Status.COMPLETED);

            // Thermal transition observed in the consumer after chunk0: stop before decoding chunk1.
            listener.hook = new PcmHook() {
                @Override
                public void onPcm(long requestId, int chunkIndex) {
                    if (requestId == 205L && chunkIndex == 0) source.set(86.0, 30.0);
                }
            };
            o = runOne(controller, listener, 205L, storm, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("mid_utterance_critical_cancels", o.status == PiperStreamingController.Outcome.Status.CANCELLED
                    && "thermal_critical".equals(o.reason) && listener.pcm(205L).size() == 1
                    && o.metrics != null && o.metrics.chunksDecoded == 1);
            listener.hook = null;
            source.set(30.0, 25.0);
            o = runOne(controller, listener, 206L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("recovery_after_mid_utterance_critical", o.status == PiperStreamingController.Outcome.Status.COMPLETED);

            // User cancellation during the first callback: no second decoder invocation.
            listener.hook = new PcmHook() {
                @Override
                public void onPcm(long requestId, int chunkIndex) {
                    if (requestId == 207L && chunkIndex == 0) holder[0].cancel(207L);
                }
            };
            o = runOne(controller, listener, 207L, storm, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("active_user_cancel_stops_next_chunk", o.status == PiperStreamingController.Outcome.Status.CANCELLED
                    && "user_cancelled".equals(o.reason) && listener.pcm(207L).size() == 1
                    && o.metrics != null && o.metrics.chunksDecoded == 1);
            listener.hook = null;
            o = runOne(controller, listener, 208L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("worker_usable_after_user_cancel", o.status == PiperStreamingController.Outcome.Status.COMPLETED);

            // Ordered bounded queue: hold active task in chunk0 callback while enqueueing/cancelling.
            final CountDownLatch inFirstCallback = new CountDownLatch(1);
            final CountDownLatch releaseFirstCallback = new CountDownLatch(1);
            listener.hook = new PcmHook() {
                @Override
                public void onPcm(long requestId, int chunkIndex) {
                    if (requestId == 210L && chunkIndex == 0) {
                        inFirstCallback.countDown();
                        try {
                            releaseFirstCallback.await(WAIT_SECONDS, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            listener.arm(210L);
            listener.arm(211L);
            listener.arm(212L);
            check("queue_accepts_active", controller.submit(210L, storm, 1.0f, PiperStreamingNative.MODE_STREAMING));
            check("queue_first_callback_reached", inFirstCallback.await(WAIT_SECONDS, TimeUnit.SECONDS));
            check("queue_accepts_pending_1", controller.submit(211L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING));
            check("queue_accepts_pending_2", controller.submit(212L, hello, 1.0f, PiperStreamingNative.MODE_STREAMING));
            check("queue_rejects_when_full", !controller.submit(213L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING));
            check("queue_reports_two_pending", controller.pendingCount() == 2);
            check("queue_cancel_pending", controller.cancel(211L));
            releaseFirstCallback.countDown();
            listener.hook = null;
            final PiperStreamingController.Outcome o210 = listener.await(210L, WAIT_SECONDS);
            final PiperStreamingController.Outcome o211 = listener.await(211L, WAIT_SECONDS);
            final PiperStreamingController.Outcome o212 = listener.await(212L, WAIT_SECONDS);
            rows.put(describe(o210, listener, fallback));
            rows.put(describe(o211, listener, fallback));
            rows.put(describe(o212, listener, fallback));
            check("queue_active_completed", o210.status == PiperStreamingController.Outcome.Status.COMPLETED && listener.pcm(210L).size() == 2);
            check("queue_pending_cancelled_before_start", o211.status == PiperStreamingController.Outcome.Status.CANCELLED
                    && "user_cancelled_before_start".equals(o211.reason) && listener.pcm(211L).isEmpty());
            check("queue_later_item_completed_after_cancel", o212.status == PiperStreamingController.Outcome.Status.COMPLETED
                    && listener.pcm(212L).size() == 1);
            final List<PcmRecord> ordered = new ArrayList<>();
            ordered.addAll(listener.pcm(210L));
            ordered.addAll(listener.pcm(212L));
            boolean orderOk = ordered.size() == 3;
            if (orderOk) {
                orderOk = ordered.get(0).requestId == 210L && ordered.get(0).chunkIndex == 0
                        && ordered.get(1).requestId == 210L && ordered.get(1).chunkIndex == 1
                        && ordered.get(2).requestId == 212L && ordered.get(2).chunkIndex == 0;
            }
            check("queue_pcm_order_210_210_212", orderOk);

            // Frame guard: F > 688 (would need an unvalidated third a12 block) falls back after encoder.
            final int[] repeated = new int[weather.length * 14];
            for (int i = 0; i < 14; i++) System.arraycopy(weather, 0, repeated, i * weather.length, weather.length);
            o = runOne(controller, listener, 220L, repeated, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            final FallbackRecorder.Call longFallback = fallback.forId(220L);
            check("unvalidated_length_falls_back", o.status == PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED
                    && o.reason != null && o.reason.startsWith("unvalidated_latent_length:")
                    && longFallback != null && longFallback.frames > 688 && o.metrics != null && o.metrics.chunksDecoded == 0
                    && listener.pcm(220L).isEmpty());
            log("LONG_FALLBACK reason=" + o.reason + " frames=" + (longFallback == null ? -1 : longFallback.frames));

            // Native input validation error is contained and routed to the fallback seam.
            o = runOne(controller, listener, 221L, new int[]{-1, 0, 2}, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, listener, fallback));
            check("native_error_falls_back", o.status == PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED
                    && o.reason != null && o.reason.startsWith("native_error:")
                    && fallback.forId(221L) != null && listener.pcm(221L).isEmpty());
        } finally {
            controller.close();
        }

        // Initialization failure: a bad model path must not poison later requests or crash the caller.
        final RecordingListener badListener = new RecordingListener();
        final FallbackRecorder badFallback = new FallbackRecorder();
        final PiperStreamingController bad = new PiperStreamingController(new File(root, "models/missing-encoder.onnx").getAbsolutePath(),
                new File(root, "models/missing-decoder.onnx").getAbsolutePath(), weather, null, null, 2, badListener, badFallback);
        try {
            check("bad_model_preload_reports_failure", bad.preload() == null && bad.getInitializationFailure() != null);
            final PiperStreamingController.Outcome o = runOne(bad, badListener, 230L, weather, 1.0f, PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
            rows.put(describe(o, badListener, badFallback));
            check("native_init_failure_falls_back", o.status == PiperStreamingController.Outcome.Status.FALLBACK_COMPLETED
                    && o.reason != null && o.reason.startsWith("native_init_failed:")
                    && badFallback.forId(230L) != null && badListener.pcm(230L).isEmpty());
        } finally {
            bad.close();
        }
        result.put("rows", rows);
        result.put("fallbackCalls", fallback.calls.size() + badFallback.calls.size());
        result.put("note", "FallbackRecorder is the prototype seam. Wiring it to the production OfflineTts whole-sentence path is intentionally not part of this isolated APK.");
    }

    private static JSONObject describe(PiperStreamingController.Outcome outcome, RecordingListener listener,
                                       FallbackRecorder fallback) throws Exception {
        final JSONObject out = outcomeJson(outcome);
        final List<PcmRecord> records = listener.pcm(outcome.requestId);
        final JSONArray chunkArray = new JSONArray();
        for (PcmRecord record : records) chunkArray.put(pcmJson(record));
        out.put("pcmReceived", chunkArray);
        final FallbackRecorder.Call call = fallback.forId(outcome.requestId);
        if (call != null) {
            final JSONObject f = new JSONObject();
            f.put("reason", call.reason);
            f.put("frames", call.frames);
            out.put("fallbackCall", f);
        }
        return out;
    }

    // ---------------------------------------------------------------- hot benchmark
    private void runHot(JSONObject result) throws Exception {
        final LinkedHashMap<String, int[]> fixtures = loadFixtures();
        final AndroidThermalSource thermal = new AndroidThermalSource(this);
        final RecordingListener listener = new RecordingListener();
        final FallbackRecorder fallback = new FallbackRecorder();
        final PiperStreamingController controller = new PiperStreamingController(encoder().getAbsolutePath(),
                decoder().getAbsolutePath(), fixtures.get("en_weather"), thermal, new ThermalGovernor(), 8, listener, fallback);
        result.put("thermalBefore", thermal.describe());
        result.put("reps", reps);
        try {
            final long initStart = System.nanoTime();
            final double[] warm = controller.preload();
            final double initMs = (System.nanoTime() - initStart) / 1_000_000.0;
            result.put("preloadWallMs", initMs);
            result.put("warmupRaw", doubles(warm));
            check("hot_preload_succeeded", warm != null && warm.length == 9);
            if (warm == null) return;
            log(String.format(Locale.US, "PRELOAD wallMs=%.1f warmTotal=%.1f enc=%.1f dec=%.1f frames=%.0f thermal=%s",
                    initMs, warm[0], warm[1], warm[2], warm[3], thermal.describe()));
            final File wavDir = new File(evidenceDir, "wav");
            if (!wavDir.mkdirs() && !wavDir.isDirectory()) throw new IllegalStateException("cannot create " + wavDir);
            final JSONArray runs = new JSONArray();
            final List<Double> rtfs = new ArrayList<>();
            long nextId = 1000L;
            int runIndex = 0;
            for (Map.Entry<String, int[]> entry : fixtures.entrySet()) {
                for (int rep = 0; rep < reps; rep++) {
                    final long id = nextId++;
                    final PiperStreamingController.Outcome outcome = runOne(controller, listener, id, entry.getValue(), 1.0f,
                            PiperStreamingNative.MODE_STREAMING, WAIT_SECONDS);
                    final List<PcmRecord> records = listener.pcm(id);
                    final short[] pcm = concat(records);
                    final double audioMs = pcm.length * 1000.0 / 16000.0;
                    final double rtf = outcome.metrics == null || audioMs <= 0 ? Double.NaN : outcome.metrics.totalMs / audioMs;
                    final PcmStats stats = new PcmStats(pcm);
                    final JSONObject run = new JSONObject();
                    run.put("runIndex", runIndex++);
                    run.put("id", entry.getKey());
                    run.put("rep", rep);
                    run.put("outcome", outcomeJson(outcome));
                    run.put("chunks", pcmArray(records));
                    run.put("audioMs", audioMs);
                    run.put("rtf", rtf);
                    run.put("pcmRms", stats.rms);
                    run.put("pcmPeak", stats.peak);
                    run.put("immediatePlaybackGapMs", immediateGapMs(records));
                    run.put("thermal", thermal.describe());
                    runs.put(run);
                    if (outcome.status == PiperStreamingController.Outcome.Status.COMPLETED && outcome.metrics != null) {
                        rtfs.add(rtf);
                        final SynthMetrics m = outcome.metrics;
                        final boolean shortRoute = m.frames <= 272;
                        boolean routeOk;
                        if (shortRoute) {
                            routeOk = records.size() == 1 && records.get(0).chunkCount == 1
                                    && records.get(0).startFrame == 0 && records.get(0).endFrame == (int) m.frames
                                    && records.get(0).contextFrames == (int) m.frames && m.chunksDecoded == 1;
                        } else {
                            routeOk = records.size() == 2 && records.get(0).startFrame == 0 && records.get(0).endFrame == 176
                                    && records.get(0).contextFrames == 182 && records.get(1).startFrame == 176
                                    && records.get(1).endFrame == (int) m.frames && records.get(1).contextFrames == (int) m.frames - 170
                                    && m.chunksDecoded == 2;
                        }
                        final boolean pcmOk = pcm.length == m.frames * 256 && stats.peak <= 27852
                                && stats.rms >= 0.10 && stats.rms <= 0.155;
                        check("route_" + entry.getKey() + "_r" + rep, routeOk);
                        check("pcm_" + entry.getKey() + "_r" + rep, pcmOk);
                        if (!shortRoute) check("gap_" + entry.getKey() + "_r" + rep, immediateGapMs(records) <= 0.0);
                        WavIO.write(new File(wavDir, entry.getKey() + ".r" + rep + ".wav"), pcm, 16000);
                        log(String.format(Locale.US, "RUN id=%s rep=%d F=%d chunks=%d enc=%.1f dec=%.1f total=%.1f audio=%.1f rtf=%.4f gain=%.4f rms=%.4f peak=%d gap=%.2f firstPcm=%.1f",
                                entry.getKey(), rep, m.frames, records.size(), m.encoderMs, m.decoderMs, m.totalMs, audioMs, rtf,
                                m.gain, stats.rms, stats.peak, immediateGapMs(records), m.firstPcmAtMs));
                    } else {
                        check("completed_" + entry.getKey() + "_r" + rep, false);
                        log("RUN_FAILED id=" + entry.getKey() + " rep=" + rep + " status=" + outcome.status + " reason=" + outcome.reason);
                    }
                }
            }
            result.put("runs", runs);
            result.put("completedRuns", rtfs.size());
            result.put("unexpectedFallbackCalls", fallback.calls.size());
            check("hot_all_runs_completed", rtfs.size() == fixtures.size() * reps);
            check("hot_no_fallback", fallback.calls.isEmpty());
            if (!rtfs.isEmpty()) {
                final double[] sorted = new double[rtfs.size()];
                for (int i = 0; i < sorted.length; i++) sorted[i] = rtfs.get(i);
                Arrays.sort(sorted);
                int le1 = 0;
                int le105 = 0;
                for (double value : sorted) {
                    if (value <= 1.0) le1++;
                    if (value <= 1.05) le105++;
                }
                final JSONObject summary = new JSONObject();
                summary.put("minRtf", sorted[0]);
                summary.put("medianRtf", sorted[sorted.length / 2]);
                summary.put("maxRtf", sorted[sorted.length - 1]);
                summary.put("le1", le1);
                summary.put("le105", le105);
                summary.put("count", sorted.length);
                result.put("summary", summary);
                log(String.format(Locale.US, "SUMMARY n=%d rtfMin=%.4f rtfMedian=%.4f rtfMax=%.4f le1=%d le105=%d",
                        sorted.length, sorted[0], sorted[sorted.length / 2], sorted[sorted.length - 1], le1, le105));
            }
            result.put("thermalAfter", thermal.describe());
            result.put("initializationMs", initMs);
        } finally {
            controller.close();
        }
    }

    private LinkedHashMap<String, int[]> loadFixtures() throws Exception {
        final File file = new File(root, "fixtures/evaluation.tsv");
        final LinkedHashMap<String, int[]> fixtures = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                final int tab = line.indexOf('\t');
                if (tab < 0) throw new IllegalArgumentException("fixture missing tab");
                final String[] tokens = line.substring(tab + 1).split(",");
                final int[] ids = new int[tokens.length];
                for (int i = 0; i < ids.length; i++) ids[i] = Integer.parseInt(tokens[i].trim());
                fixtures.put(line.substring(0, tab), ids);
            }
        }
        if (fixtures.size() != 13) throw new IllegalStateException("expected 13 evaluation fixtures, got " + fixtures.size());
        return fixtures;
    }
}
