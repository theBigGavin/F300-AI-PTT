package com.f300.aiptt.piperstream.probe;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Minimal PCM16 mono 16 kHz WAV reader/writer for device evidence capture. */
public final class WavIO {
    private WavIO() {}

    public static void write(File file, short[] samples, int sampleRate) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("mkdirs " + parent);
        try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
            final int dataBytes = samples.length * 2;
            writeAscii(out, "RIFF");
            writeIntLE(out, 36 + dataBytes);
            writeAscii(out, "WAVEfmt ");
            writeIntLE(out, 16);
            writeShortLE(out, 1);
            writeShortLE(out, 1);
            writeIntLE(out, sampleRate);
            writeIntLE(out, sampleRate * 2);
            writeShortLE(out, 2);
            writeShortLE(out, 16);
            writeAscii(out, "data");
            writeIntLE(out, dataBytes);
            for (short sample : samples) writeShortLE(out, sample);
        }
    }

    public static short[] read(File file) throws IOException {
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] header = new byte[12];
            readFully(in, header);
            if (!ascii(header, 0, "RIFF") || !ascii(header, 8, "WAVE")) throw new IOException("not RIFF/WAVE: " + file);
            while (true) {
                byte[] chunk = new byte[8];
                readFully(in, chunk);
                final String id = new String(chunk, 0, 4, "US-ASCII");
                final int size = intLE(chunk, 4);
                if (size < 0) throw new IOException("negative chunk size");
                if ("data".equals(id)) {
                    if ((size & 1) != 0) throw new IOException("odd PCM16 data size");
                    byte[] data = new byte[size];
                    readFully(in, data);
                    short[] samples = new short[size / 2];
                    for (int i = 0; i < samples.length; i++) {
                        samples[i] = (short) ((data[i * 2] & 0xff) | (data[i * 2 + 1] << 8));
                    }
                    return samples;
                }
                long skip = size + (size & 1);
                while (skip > 0) {
                    long done = in.skip(skip);
                    if (done <= 0) throw new IOException("truncated WAV before data: " + file);
                    skip -= done;
                }
            }
        }
    }

    private static void readFully(BufferedInputStream in, byte[] target) throws IOException {
        int offset = 0;
        while (offset < target.length) {
            int count = in.read(target, offset, target.length - offset);
            if (count < 0) throw new IOException("unexpected EOF");
            offset += count;
        }
    }

    private static boolean ascii(byte[] data, int offset, String expected) {
        for (int i = 0; i < expected.length(); i++) if (data[offset + i] != (byte) expected.charAt(i)) return false;
        return true;
    }

    private static int intLE(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16) | (data[offset + 3] << 24);
    }

    private static void writeAscii(BufferedOutputStream out, String value) throws IOException {
        out.write(value.getBytes("US-ASCII"));
    }

    private static void writeShortLE(BufferedOutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >>> 8) & 0xff);
    }

    private static void writeIntLE(BufferedOutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >>> 8) & 0xff);
        out.write((value >>> 16) & 0xff);
        out.write((value >>> 24) & 0xff);
    }
}
