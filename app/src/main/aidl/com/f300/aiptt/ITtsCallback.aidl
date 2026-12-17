package com.f300.aiptt;

interface ITtsCallback {
    void onChunk(in float[] samples);
    void onDone();
    void onError(String message);
}
