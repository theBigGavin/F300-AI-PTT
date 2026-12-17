package com.f300.aiptt;

import com.f300.aiptt.ITtsCallback;

interface ITtsService {
    String getStatus();
    int getSampleRate();
    void generate(int token, String text, float speed, ITtsCallback callback);
    void cancel(int token);
    void configureForBenchmark(int maxCallbackSamples, int maxChars);
}
