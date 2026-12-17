package com.f300.aiptt;

interface IAsrService {
    String getStatus();
    void reset();
    void append(in byte[] pcm16LittleEndian);
    String decode(boolean finalFlag);
}
