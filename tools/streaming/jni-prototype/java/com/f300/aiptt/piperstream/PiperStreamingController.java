package com.f300.aiptt.piperstream;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Single-engine ordered queue, cooperative cancellation, thermal admission and fallback seam.
 *
 * <p>The prototype deliberately does not bind to {@code TtsEngineService}. A production
 * adapter supplies a {@link FallbackHandler} that calls the existing whole-sentence path
 * and a {@link Listener} that forwards PCM to the existing playback pipeline.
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
        /** Returns true when the fallback produced its audio successfully. */
        boolean generate(long requestId, int[] phonemeIds, float speed, String reason, SynthMetrics candidateMetrics)
                throws Exception;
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
        worker = new Thread(this::workerLoop, "f300-piper-streaming-jni-prototype");
        worker.setDaemon(true);
        worker.start();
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
                task.cancelled = true;
                task.cancelReason = "thermal_critical";
                finishCancelled(task);
                return;
            }
            if (action == ThermalGovernor.Action.FALLBACK) {
                runFallback(task, "thermal_hot", null);
                return;
            }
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
                finishCancelled(task, metrics);
            } else {
                emitOutcome(new Outcome(task.id, Outcome.Status.CANCELLED, "native_cancelled", metrics,
                        elapsedMs(task.submittedNanos)));
            }
        } catch (Throwable error) {
            if (task.listenerFailure != null) {
                emitOutcome(new Outcome(task.id, Outcome.Status.FAILED, "listener_failed: " + task.listenerFailure,
                        metricsHolder[0], elapsedMs(task.submittedNanos)));
            } else if (task.cancelled) {
                finishCancelled(task, metricsHolder[0]);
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
        try {
            final boolean ok = fallback.generate(task.id, task.ids, task.speed, reason, metrics);
            emitOutcome(new Outcome(task.id, ok ? Outcome.Status.FALLBACK_COMPLETED : Outcome.Status.FALLBACK_FAILED,
                    reason, metrics, elapsedMs(task.submittedNanos)));
        } catch (Throwable error) {
            emitOutcome(new Outcome(task.id, Outcome.Status.FALLBACK_FAILED,
                    reason + "; fallback threw " + error, metrics, elapsedMs(task.submittedNanos)));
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
}
