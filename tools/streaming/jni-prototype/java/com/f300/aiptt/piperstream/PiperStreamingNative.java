package com.f300.aiptt.piperstream;

/**
 * Thin Java surface over the direct ONNX Runtime JNI prototype.
 *
 * <p>{@link #synthesize} is synchronous, serialized per native handle and calls
 * {@link PcmCallback#onPcm} as each decoded chunk has been leveled and soft-limited.
 * Returning {@code false} from the callback stops before the next decoder invocation.
 */
public final class PiperStreamingNative {
    static {
        System.loadLibrary("piper_streaming_jni");
    }

    public static final int SAMPLE_RATE = 16000;
    public static final int MODE_REFERENCE = 0;
    public static final int MODE_STREAMING = 1;

    public interface PcmCallback {
        boolean onPcm(long requestId, short[] pcm, int chunkIndex, int chunkCount,
                      int startFrame, int endFrame, int contextFrames, boolean last);
    }

    private PiperStreamingNative() {}

    /** Loads both sessions. Throws IllegalStateException when a model cannot be loaded. */
    public static long create(String encoderPath, String decoderPath) {
        return nativeCreate(encoderPath, decoderPath);
    }

    /** Runs one encoder pass and one decoder pass, discarding audio. */
    public static double[] warmup(long handle, int[] phonemeIds, float speed) {
        return nativeWarmup(handle, phonemeIds, speed);
    }

    public static SynthMetrics synthesize(long handle, int[] phonemeIds, float speed, int mode,
                                          long requestId, PcmCallback callback) {
        return SynthMetrics.from(nativeSynthesize(handle, phonemeIds, speed, mode, requestId, callback));
    }

    public static void destroy(long handle) {
        nativeDestroy(handle);
    }

    /** Test hook for the exact whole-utterance production gain/limiter/fade reference. */
    public static short[] processReference(float[] rawSamples, int sampleRate) {
        return nativeProcessReference(rawSamples, sampleRate);
    }

    private static native long nativeCreate(String encoderPath, String decoderPath);
    private static native double[] nativeWarmup(long handle, int[] phonemeIds, float speed);
    private static native double[] nativeSynthesize(long handle, int[] phonemeIds, float speed, int mode,
                                                     long requestId, PcmCallback callback);
    private static native void nativeDestroy(long handle);
    private static native short[] nativeProcessReference(float[] rawSamples, int sampleRate);
}
