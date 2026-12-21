package com.f300.aiptt.piperstream;

/** Immutable view of the timing/routing metrics returned by the JNI primitive. */
public final class SynthMetrics {
    public static final int STATUS_OK = 0;
    public static final int STATUS_CANCELLED = 1;
    public static final int STATUS_FALLBACK_REQUIRED = 2;

    public final int status;
    public final double encoderMs;
    public final double decoderMs;
    public final double totalMs;
    public final long frames;
    public final long channels;
    public final long chunksDecoded;
    public final long chunksDelivered;
    public final double firstChunkDecodeMs;
    public final double firstPcmAtMs;
    public final long audioSamples;
    public final double gain;
    public final double latentMin;
    public final double latentMax;
    /**
     * Effective PCM route selected after the encoder measured the real frame count:
     * {@link PiperStreamingNative#MODE_STREAMING} only for an exact single chunk, otherwise
     * {@link PiperStreamingNative#MODE_REFERENCE}; -1 when no PCM route ran.
     */
    public final int effectiveMode;

    private SynthMetrics(double[] v) {
        if (v == null || v.length < 14) throw new IllegalArgumentException("incomplete native metrics");
        status = (int) v[0];
        encoderMs = v[1];
        decoderMs = v[2];
        totalMs = v[3];
        frames = (long) v[4];
        channels = (long) v[5];
        chunksDecoded = (long) v[6];
        chunksDelivered = (long) v[7];
        firstChunkDecodeMs = v[8];
        firstPcmAtMs = v[9];
        audioSamples = (long) v[10];
        gain = v[11];
        latentMin = v[12];
        latentMax = v[13];
        effectiveMode = v.length >= 15 ? (int) v[14] : -1;
    }

    public static SynthMetrics from(double[] values) {
        return new SynthMetrics(values);
    }
}
