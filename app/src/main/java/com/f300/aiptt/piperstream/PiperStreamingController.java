package com.f300.aiptt.piperstream;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Single-engine ordered queue, cooperative cancellation, thermal admission and fallback seam.
 *
 * <p>Production copy of the P1 controller. The candidate stays behind a default-off switch
 * in {@code TtsEngineService}; the adapter supplies a {@link FallbackHandler} that drives
 * the existing sherpa {@code OfflineTts} voice and a {@link Listener} that forwards PCM to
 * the existing Binder/playback pipeline.
 */
public final class PiperStreamingController implements AutoCloseable {
    /** Validated a12 warmup sentence "The weather is nice today." (55 phoneme IDs). */
    private static final int[] DEFAULT_WARMUP_IDS = {
        1,0,41,0,59,0,3,0,35,0,120,0,61,0,41,0,60,0,88,0,3,0,74,0,38,0,3,0,26,0,120,0,14,0,74,0,31,0,3,0,
        32,0,59,0,17,0,120,0,18,0,74,0,10,0,2
    };

    public interface ThermalSource {
        ThermalGovernor.Reading read();
    }

    public interface Listener {
        /** Called on the synthesis worker for each PCM chunk. Cancelling the active request here stops later chunks. */
        void onPcm(long requestId, short[] pcm, int chunkIndex, int chunkCount,
                   int startFrame, int endFrame, int contextFrames, boolean last);

        void onOutcome(Outcome outcome);
    }

    /** Existing whole-sentence production path plug-in. */
    public interface FallbackHandler {
        /**
         * Returns true when the fallback produced its audio successfully. {@code cancelled}
         * becomes true when the active request is cancelled while whole-sentence synthesis runs.
         */
        boolean generate(long requestId, int[] phonemeIds, float speed, String reason,
                         SynthMetrics candidateMetrics, BooleanSupplier cancelled) throws Exception;
    }

    public static final class Outcome {
        public enum Status { COMPLETED, CANCELLED, FAILED, FALLBACK_COMPLETED, FALLBACK_FAILED }

        public final long requestId;
        public final Status status;
        public final String reason;
        public final SynthMetrics metrics;
        public final long elapsedMs;

        Outcome(long requestId, Status status, String reason, SynthMetrics metrics, long elapsedMs) {
            this.requestId = requestId;
            this.status = status;
            this.reason = reason;
            this.metrics = metrics;
            this.elapsedMs = elapsedMs;
        }
    }

    private static final class Task {
        final long id;
        final int[] ids;
        final float speed;
        final int mode;
        final long submittedNanos;
        volatile boolean cancelled;
        volatile String cancelReason;
        volatile Throwable listenerFailure;
        volatile long deliveredSamples;
        /**
         * True while the request is being served by the existing production OfflineTts path.
         * The thermal watchdog may abort experimental candidate synthesis, but must never abort
         * this baseline path: real T2 calibration shows production fallback itself is the hottest
         * normal workload, and cancelling it would turn thermal protection into audible dropouts.
         */
        volatile boolean fallbackActive;

        Task(long id, int[] ids, float speed, int mode) {
            this.id = id;
            this.ids = ids;
            this.speed = speed;
            this.mode = mode;
            this.submittedNanos = System.nanoTime();
        }
    }

    private final String encoderPath;
    private final String decoderPath;
    private final int[] warmupIds;
    private final ThermalSource thermalSource;
    private final ThermalGovernor governor;
    private final int queueCapacity;
    private final Listener listener;
    private final FallbackHandler fallback;
    private final Object lock = new Object();
    private final Object engineLock = new Object();
    private final ArrayDeque<Task> pending = new ArrayDeque<>();
    private Task active;
    private boolean released;
    private long nativeHandle;
    private Throwable initFailure;
    private double[] warmupValues;
    private final Thread worker;
    private final Thread thermalWatchdog;

    public PiperStreamingController(String encoderPath, String decoderPath, int[] warmupIds,
                                    ThermalSource thermalSource, ThermalGovernor governor,
                                    int queueCapacity, Listener listener, FallbackHandler fallback) {
        if (encoderPath == null || decoderPath == null || listener == null) {
            throw new IllegalArgumentException("paths and listener are required");
        }
        if (queueCapacity < 1) throw new IllegalArgumentException("queueCapacity must be >= 1");
        this.encoderPath = encoderPath;
        this.decoderPath = decoderPath;
        this.warmupIds = warmupIds == null || warmupIds.length == 0 ? DEFAULT_WARMUP_IDS.clone() : warmupIds.clone();
        this.thermalSource = thermalSource;
        this.governor = governor;
        this.queueCapacity = queueCapacity;
        this.listener = listener;
        this.fallback = fallback;
        worker = new Thread(this::workerLoop, "f300-piper-streaming-jni");
        worker.setDaemon(true);
        worker.start();
        if (governor != null && thermalSource != null) {
            thermalWatchdog = new Thread(this::thermalWatchLoop, "f300-piper-thermal-watchdog");
            thermalWatchdog.setDaemon(true);
            thermalWatchdog.start();
        } else {
            thermalWatchdog = null;
        }
    }

    /**
     * Optionally called during service startup so both ORT sessions and allocators are
     * resident before the first user request. Returns raw warmup metrics from JNI.
     */
    public double[] preload() {
        ensureEngine();
        synchronized (engineLock) {
            return warmupValues == null ? null : warmupValues.clone();
        }
    }

    public Throwable getInitializationFailure() {
        synchronized (engineLock) {
            return initFailure;
        }
    }

    /** Enqueues one utterance. Returns false when the bounded pending queue is full. */
    public boolean submit(long requestId, int[] phonemeIds, float speed, int mode) {
        if (phonemeIds == null) throw new IllegalArgumentException("phonemeIds must not be null");
        if (mode != PiperStreamingNative.MODE_REFERENCE && mode != PiperStreamingNative.MODE_STREAMING) {
            throw new IllegalArgumentException("unknown PCM mode");
        }
        if (!Float.isFinite(speed) || speed <= 0f) throw new IllegalArgumentException("speed must be positive");
        final Task task = new Task(requestId, phonemeIds.clone(), speed, mode);
        synchronized (lock) {
            if (released) throw new IllegalStateException("controller is closed");
            if ((active != null && active.id == requestId) || containsPendingLocked(requestId)) {
                throw new IllegalArgumentException("duplicate request id " + requestId);
            }
            if (pending.size() >= queueCapacity) return false;
            pending.addLast(task);
            lock.notifyAll();
            return true;
        }
    }

    /** Cancels an active request at the next safe boundary or removes it from the queue. */
    public boolean cancel(long requestId) {
        Task removed = null;
        synchronized (lock) {
            if (active != null && active.id == requestId) {
                active.cancelled = true;
                active.cancelReason = "user_cancelled";
                return true;
            }
            for (Task task : pending) {
                if (task.id == requestId) {
                    removed = task;
                    break;
                }
            }
            if (removed != null) pending.remove(removed);
        }
        if (removed != null) {
            emitOutcome(new Outcome(requestId, Outcome.Status.CANCELLED, "user_cancelled_before_start", null,
                    elapsedMs(removed.submittedNanos)));
            return true;
        }
        return false;
    }

    public int cancelAll() {
        List<Task> removed;
        synchronized (lock) {
            if (active != null) {
                active.cancelled = true;
                active.cancelReason = "user_cancelled";
            }
            removed = new ArrayList<>(pending);
            pending.clear();
        }
        for (Task task : removed) {
            emitOutcome(new Outcome(task.id, Outcome.Status.CANCELLED, "user_cancelled_before_start", null,
                    elapsedMs(task.submittedNanos)));
        }
        return removed.size();
    }

    public int pendingCount() {
        synchronized (lock) {
            return pending.size();
        }
    }

    public long activeRequestId() {
        synchronized (lock) {
            return active == null ? -1L : active.id;
        }
    }

    /** Stops accepting work, cooperatively cancels, and releases both sessions after the worker exits. */
    @Override
    public void close() {
        List<Task> removed;
        synchronized (lock) {
            if (released) return;
            released = true;
            if (active != null) {
                active.cancelled = true;
                active.cancelReason = "controller_closed";
            }
            removed = new ArrayList<>(pending);
            pending.clear();
            lock.notifyAll();
        }
        for (Task task : removed) {
            emitOutcome(new Outcome(task.id, Outcome.Status.CANCELLED, "controller_closed_before_start", null,
                    elapsedMs(task.submittedNanos)));
        }
        try {
            worker.join(15000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean containsPendingLocked(long requestId) {
        for (Task task : pending) if (task.id == requestId) return true;
        return false;
    }

    /**
     * P3: reference decoding of a long utterance has no mid-decode PCM callback, so admission
     * checks alone cannot stop an active job that crosses CRITICAL while it is running. This
     * lightweight watchdog observes the same filtered thermal source every 200 ms, including
     * while idle, so HOT/CRITICAL transitions are never missed between requests. At CRITICAL it
     * aborts only an active candidate synthesis via the cooperative cancel flag; a request that
     * has entered the production fallback is protected and allowed to finish. NORMAL/WARM/HOT
     * behavior is unchanged here.
     */
    private void thermalWatchLoop() {
        while (true) {
            final Task task;
            synchronized (lock) {
                if (released) return;
                task = active;
            }
            try {
                final ThermalGovernor.Level level = governor.observe(safeReading());
                if (task != null
                        && ThermalGovernor.actionFor(level) == ThermalGovernor.Action.ABORT
                        && !task.fallbackActive
                        && !task.cancelled) {
                    task.cancelled = true;
                    task.cancelReason = "thermal_critical";
                }
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(THERMAL_WATCHDOG_INTERVAL_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void workerLoop() {
        try {
            while (true) {
                Task task;
                synchronized (lock) {
                    while (!released && pending.isEmpty()) {
                        try {
                            lock.wait();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    if (released) return;
                    task = pending.pollFirst();
                    active = task;
                }
                try {
                    process(task);
                } catch (Throwable unexpected) {
                    emitOutcome(new Outcome(task.id, Outcome.Status.FAILED, "controller_exception: " + unexpected,
                            null, elapsedMs(task.submittedNanos)));
                } finally {
                    synchronized (lock) {
                        active = null;
                        lock.notifyAll();
                    }
                }
            }
        } finally {
            synchronized (engineLock) {
                if (nativeHandle != 0L) {
                    PiperStreamingNative.destroy(nativeHandle);
                    nativeHandle = 0L;
                }
            }
        }
    }

    private void ensureEngine() {
        synchronized (engineLock) {
            if (nativeHandle != 0L || initFailure != null) return;
            long handle = 0L;
            try {
                handle = PiperStreamingNative.create(encoderPath, decoderPath);
                final double[] warm = PiperStreamingNative.warmup(handle, warmupIds, 1.0f);
                if (warm == null || warm.length < 9) throw new IllegalStateException("warmup returned incomplete metrics");
                nativeHandle = handle;
                warmupValues = warm;
            } catch (Throwable error) {
                if (handle != 0L) {
                    try {
                        PiperStreamingNative.destroy(handle);
                    } catch (Throwable ignored) {
                    }
                }
                initFailure = error;
            }
        }
    }

    private void process(Task task) {
        if (task.cancelled) {
            finishCancelled(task);
            return;
        }
        if (governor != null && thermalSource != null) {
            final ThermalGovernor.Level level = governor.observe(safeReading());
            final ThermalGovernor.Action action = ThermalGovernor.actionFor(level);
            if (action == ThermalGovernor.Action.ABORT) {
                // CRITICAL is a candidate kill switch, not a production TTS outage. New work
                // falls back to the existing whole-sentence path, which is allowed to finish.
                runFallback(task, "thermal_critical", null);
                return;
            }
            if (action == ThermalGovernor.Action.FALLBACK) {
                runFallback(task, "thermal_hot", null);
                return;
            }
        }
        // P3: skip the candidate encoder entirely for utterances whose calibrated duration
        // estimate is clearly above the validated two-chunk limit. The estimate can only
        // route work to the existing production path; native F<=688 remains authoritative.
        final PiperFrameBudget.Prediction framePrediction = PiperFrameBudget.predict(task.ids, task.speed);
        if (framePrediction.directFallback) {
            runFallback(task, PiperFrameBudget.directFallbackReason(framePrediction), null);
            return;
        }
        ensureEngine();
        final long handle;
        final Throwable failure;
        synchronized (engineLock) {
            handle = nativeHandle;
            failure = initFailure;
        }
        if (handle == 0L) {
            runFallback(task, "native_init_failed: " + (failure == null ? "unknown" : failure.getMessage()), null);
            return;
        }
        final SynthMetrics[] metricsHolder = new SynthMetrics[1];
        try {
            final SynthMetrics metrics = PiperStreamingNative.synthesize(handle, task.ids, task.speed, task.mode,
                    task.id, new PiperStreamingNative.PcmCallback() {
                        @Override
                        public boolean onPcm(long requestId, short[] pcm, int chunkIndex, int chunkCount,
                                             int startFrame, int endFrame, int contextFrames, boolean last) {
                            if (task.cancelled) return false;
                            if (governor != null && thermalSource != null) {
                                final ThermalGovernor.Level level = governor.observe(safeReading());
                                if (ThermalGovernor.actionFor(level) == ThermalGovernor.Action.ABORT) {
                                    task.cancelled = true;
                                    task.cancelReason = "thermal_critical";
                                    return false;
                                }
                            }
                            try {
                                listener.onPcm(requestId, pcm, chunkIndex, chunkCount, startFrame, endFrame,
                                        contextFrames, last);
                                task.deliveredSamples += pcm.length;
                            } catch (Throwable error) {
                                task.listenerFailure = error;
                                return false;
                            }
                            // The consumer may have observed a thermal transition (or a switchable
                            // test source may have crossed CRITICAL) while handling this chunk.
                            // Re-read now so native returns before decoding the next chunk.
                            if (!task.cancelled && governor != null && thermalSource != null) {
                                final ThermalGovernor.Level postLevel = governor.observe(safeReading());
                                if (ThermalGovernor.actionFor(postLevel) == ThermalGovernor.Action.ABORT) {
                                    task.cancelled = true;
                                    task.cancelReason = "thermal_critical";
                                }
                            }
                            return !task.cancelled;
                        }
                    });
            metricsHolder[0] = metrics;
            if (metrics.status == SynthMetrics.STATUS_OK) {
                emitOutcome(new Outcome(task.id, Outcome.Status.COMPLETED, "ok", metrics, elapsedMs(task.submittedNanos)));
            } else if (metrics.status == SynthMetrics.STATUS_FALLBACK_REQUIRED) {
                runFallback(task, "unvalidated_latent_length:" + metrics.frames, metrics);
            } else if (task.listenerFailure != null) {
                emitOutcome(new Outcome(task.id, Outcome.Status.FAILED, "listener_failed: " + task.listenerFailure,
                        metrics, elapsedMs(task.submittedNanos)));
            } else if (task.cancelled) {
                if (canSeamlesslyFallback(task)) {
                    // CRITICAL stopped the experimental candidate before any of its PCM reached
                    // the consumer. Serve the same utterance from the production path instead
                    // of surfacing a thermal error for a sentence the user has not heard yet.
                    clearThermalAbort(task);
                    runFallback(task, "thermal_critical", metrics);
                } else {
                    finishCancelled(task, metrics);
                }
            } else {
                emitOutcome(new Outcome(task.id, Outcome.Status.CANCELLED, "native_cancelled", metrics,
                        elapsedMs(task.submittedNanos)));
            }
            } catch (Throwable error) {
                if (task.listenerFailure != null) {
                    emitOutcome(new Outcome(task.id, Outcome.Status.FAILED, "listener_failed: " + task.listenerFailure,
                            metricsHolder[0], elapsedMs(task.submittedNanos)));
                } else if (task.cancelled) {
                    if (canSeamlesslyFallback(task)) {
                        clearThermalAbort(task);
                        runFallback(task, "thermal_critical", metricsHolder[0]);
                    } else {
                        finishCancelled(task, metricsHolder[0]);
                    }
                } else if (task.deliveredSamples > 0) {
                    // Audio from the candidate has already reached the consumer. Re-running the
                    // whole sentence would repeat its beginning, so surface a failure instead.
                    emitOutcome(new Outcome(task.id, Outcome.Status.FAILED,
                            "native_error_after_pcm: " + error.getClass().getSimpleName() + ": " + error.getMessage(),
                            metricsHolder[0], elapsedMs(task.submittedNanos)));
                } else {
                    runFallback(task, "native_error: " + error.getClass().getSimpleName() + ": " + error.getMessage(),
                            metricsHolder[0]);
            }
        }
    }

    private ThermalGovernor.Reading safeReading() {
        try {
            final ThermalGovernor.Reading reading = thermalSource.read();
            return reading == null ? ThermalGovernor.Reading.invalid() : reading;
        } catch (Throwable ignored) {
            return ThermalGovernor.Reading.invalid();
        }
    }

    private void finishCancelled(Task task) {
        finishCancelled(task, null);
    }

    /**
     * A thermal abort is seamless only when the experimental candidate was stopped before any
     * of its PCM reached the consumer. In that case the production fallback can deliver the
     * whole sentence without repeating or truncating audio. User cancellation and any failure
     * after candidate audio was delivered still surface as CANCELLED/FAILED.
     */
    private boolean canSeamlesslyFallback(Task task) {
        return "thermal_critical".equals(task.cancelReason)
                && task.deliveredSamples == 0
                && task.listenerFailure == null;
    }

    private void clearThermalAbort(Task task) {
        task.cancelled = false;
        task.cancelReason = null;
    }

    private void finishCancelled(Task task, SynthMetrics metrics) {
        emitOutcome(new Outcome(task.id, Outcome.Status.CANCELLED,
                task.cancelReason == null ? "cancelled" : task.cancelReason, metrics, elapsedMs(task.submittedNanos)));
    }

    private void runFallback(Task task, String reason, SynthMetrics metrics) {
        if (task.cancelled) {
            finishCancelled(task, metrics);
            return;
        }
        if (fallback == null) {
            emitOutcome(new Outcome(task.id, Outcome.Status.FALLBACK_FAILED, reason + " (no fallback handler)",
                    metrics, elapsedMs(task.submittedNanos)));
            return;
        }
        task.fallbackActive = true;
        try {
            final boolean ok = fallback.generate(task.id, task.ids, task.speed, reason, metrics,
                    () -> task.cancelled);
            if (task.cancelled) {
                finishCancelled(task, metrics);
            } else {
                emitOutcome(new Outcome(task.id, ok ? Outcome.Status.FALLBACK_COMPLETED : Outcome.Status.FALLBACK_FAILED,
                        reason, metrics, elapsedMs(task.submittedNanos)));
            }
        } catch (Throwable error) {
            if (task.cancelled) {
                finishCancelled(task, metrics);
            } else {
                emitOutcome(new Outcome(task.id, Outcome.Status.FALLBACK_FAILED,
                        reason + "; fallback threw " + error, metrics, elapsedMs(task.submittedNanos)));
            }
        } finally {
            task.fallbackActive = false;
        }
    }

    private void emitOutcome(Outcome outcome) {
        try {
            listener.onOutcome(outcome);
        } catch (Throwable ignored) {
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static final long THERMAL_WATCHDOG_INTERVAL_MS = 200L;
}
