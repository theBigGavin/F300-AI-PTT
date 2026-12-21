package com.f300.aiptt.piperstream;

import java.util.Locale;

/**
 * Pre-encoder frame-count guard for the opt-in Piper split-decoder candidate.
 *
 * <p>The native encoder already rejects a measured {@code F > 688}, but by then it has paid
 * the full encoder cost. This lightweight additive phoneme-duration estimate is fitted on
 * real FP32 encoder samples of the production compact frontend (338 utterances x 8 draws).
 * The guard fires only above 740 predicted frames, leaving an explicit margin above the
 * validated 688-frame limit to absorb stochastic duration noise and the quantized encoder
 * shift. A missed prediction is still caught by the native F guard after the encoder; this
 * estimate is never used to admit a longer utterance into the decoder.
 */
public final class PiperFrameBudget {
    public static final int SINGLE_CHUNK_MAX_FRAMES = 272;
    public static final int MAX_VALIDATED_FRAMES = 688;
    public static final double PRE_ENCODER_GUARD_FRAMES = 740.0d;
    private static final double INTERCEPT_FRAMES = 3.823541613782512d;

    /** Ridge additive weights, token IDs 0..153, frames at speed 1.0. */
    private static final double[] TOKEN_WEIGHTS_FRAMES = {
            4.269735d, 0.0d, 0.0d, -2.678710d, 2.730863d, 0.0d, 0.392925d, 1.844548d,
            9.830746d, 0.0d, 0.666148d, 17.811493d, 1.838160d, -4.991525d, 1.263999d, 1.935736d,
            0.0d, -6.896253d, 1.511674d, -7.113355d, -4.120369d, -4.072602d, 3.989696d, -3.692936d,
            1.142489d, -6.859515d, -3.073514d, 2.044598d, -3.714007d, 0.0d, 0.0d, -2.205317d,
            0.098566d, 8.537462d, -3.166839d, -0.113822d, 0.0d, 0.0d, 1.683706d, 3.806399d,
            0.0d, -4.820719d, 0.0d, 0.0d, -0.538378d, 0.0d, 0.0d, 0.0d,
            0.0d, 0.0d, -0.048539d, 6.229709d, 0.0d, 0.0d, 3.400918d, 0.0d,
            0.0d, 0.0d, 0.0d, 1.917673d, 1.318899d, 0.638208d, 6.812926d, 0.0d,
            0.0d, 0.0d, -6.053605d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            0.0d, 0.0d, 0.022666d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            -3.123894d, 0.0d, 0.0d, 0.0d, -2.772221d, 0.0d, 0.0d, 0.0d,
            -6.345121d, 0.0d, 0.0d, 0.0d, 5.166984d, 0.0d, 5.815518d, 0.0d,
            0.0d, 0.0d, 0.0d, 0.0d, -6.223808d, -1.955333d, 0.0d, 0.0d,
            0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            0.869564d, 0.671792d, -7.544185d, 0.0d, 0.0d, 0.0d, -1.701870d, 0.0d,
            7.575804d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d,
            -1.955333d, 0.0d, 0.0d, 0.0d, 0.0d, 0.0d, -1.518366d, 0.0d,
            0.0d, 0.0d,
    };

    public static final class Prediction {
        public final double estimatedFrames;
        public final boolean directFallback;

        Prediction(double estimatedFrames, boolean directFallback) {
            this.estimatedFrames = estimatedFrames;
            this.directFallback = directFallback;
        }
    }

    private PiperFrameBudget() {}

    public static double estimateFramesAtUnitSpeed(int[] phonemeIds) {
        double frames = INTERCEPT_FRAMES;
        if (phonemeIds != null) {
            for (int id : phonemeIds) {
                if (id >= 0 && id < TOKEN_WEIGHTS_FRAMES.length) frames += TOKEN_WEIGHTS_FRAMES[id];
            }
        }
        return Math.max(0.0d, frames);
    }

    public static double estimateFrames(int[] phonemeIds, float speed) {
        final double atUnitSpeed = estimateFramesAtUnitSpeed(phonemeIds);
        if (!Float.isFinite(speed) || speed <= 0.0f) return atUnitSpeed;
        return atUnitSpeed / speed;
    }

    public static Prediction predict(int[] phonemeIds, float speed) {
        final double estimated = estimateFrames(phonemeIds, speed);
        return new Prediction(estimated, estimated > PRE_ENCODER_GUARD_FRAMES);
    }

    public static String directFallbackReason(Prediction prediction) {
        return String.format(
                Locale.US,
                "pre_encoder_frame_guard: predictedF=%.1f guardF=%.1f validatedMaxF=%d",
                prediction.estimatedFrames,
                PRE_ENCODER_GUARD_FRAMES,
                MAX_VALIDATED_FRAMES);
    }
}
