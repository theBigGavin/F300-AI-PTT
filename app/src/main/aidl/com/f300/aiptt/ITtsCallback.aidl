package com.f300.aiptt;

interface ITtsCallback {
    void onChunk(in float[] samples);
    // Final 16 kHz PCM16 little-endian bytes from the opt-in streaming candidate.
    // Never called on the default path. AIDL has no short[] parameter type.
    void onPcm16(in byte[] pcmLittleEndian);
    void onDone();
    void onError(String message);
}
