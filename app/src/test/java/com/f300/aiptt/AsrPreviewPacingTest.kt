package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrPreviewPacingTest {
    @Test
    fun waitsForEnoughAudioBeforeTheFirstPreview() {
        assertFalse(AsrPreviewPacing.shouldStartPreview(audioMs = 0, lastDecodedAudioMs = 0, sinceLastDecodeMs = 0, hasPreviewed = false))
        assertFalse(AsrPreviewPacing.shouldStartPreview(audioMs = 299, lastDecodedAudioMs = 0, sinceLastDecodeMs = 5_000, hasPreviewed = false))
        assertTrue(AsrPreviewPacing.shouldStartPreview(audioMs = 300, lastDecodedAudioMs = 0, sinceLastDecodeMs = 0, hasPreviewed = false))
        assertTrue(AsrPreviewPacing.shouldStartPreview(audioMs = 640, lastDecodedAudioMs = 0, sinceLastDecodeMs = 0, hasPreviewed = false))
    }

    @Test
    fun afterAPreviewTheNextOneStartsAsSoonAsNewAudioExistsInsteadOfWaitingForDecodeTime() {
        // A 2.5 s decode no longer forces a 2.5 s idle: only new audio growth + a tiny yield matter.
        assertFalse(AsrPreviewPacing.shouldStartPreview(audioMs = 2_679, lastDecodedAudioMs = 2_500, sinceLastDecodeMs = 500, hasPreviewed = true))
        assertFalse(AsrPreviewPacing.shouldStartPreview(audioMs = 2_680, lastDecodedAudioMs = 2_500, sinceLastDecodeMs = 9, hasPreviewed = true))
        assertTrue(AsrPreviewPacing.shouldStartPreview(audioMs = 2_680, lastDecodedAudioMs = 2_500, sinceLastDecodeMs = 16, hasPreviewed = true))
        assertTrue(AsrPreviewPacing.shouldStartPreview(audioMs = 6_000, lastDecodedAudioMs = 2_500, sinceLastDecodeMs = 16, hasPreviewed = true))
    }

    @Test
    fun growthIsMeasuredFromTheAudioSnapshotTheDecoderActuallySaw() {
        // Decoded at 4.0 s while 1.2 s of audio queued up; the queued backlog alone is enough for the
        // next preview once the executor picks it up.
        assertFalse(AsrPreviewPacing.shouldStartPreview(audioMs = 4_179, lastDecodedAudioMs = 4_000, sinceLastDecodeMs = 100, hasPreviewed = true))
        assertTrue(AsrPreviewPacing.shouldStartPreview(audioMs = 4_180, lastDecodedAudioMs = 4_000, sinceLastDecodeMs = 100, hasPreviewed = true))
    }
}
