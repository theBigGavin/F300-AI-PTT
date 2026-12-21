package com.f300.aiptt;

import com.f300.aiptt.ITtsCallback;

interface ITtsService {
    String getStatus();
    int getSampleRate();
    void generate(int token, String text, float speed, ITtsCallback callback);
    void cancel(int token);
    void configureForBenchmark(int maxCallbackSamples, int maxChars);
    // Default-off Piper split-decoder streaming candidate (0=off, 1=streaming, 2=reference).
    void configurePiperStreaming(int mode);
    String preloadPiperStreaming();
    String getPiperStreamingDiagnostics();
    // Debug-build-only instrumentation hooks; release builds ignore them.
    void setPiperStreamingTestFault(int fault);
    void setPiperStreamingTestThermal(double cpuC, double batteryC);
}
