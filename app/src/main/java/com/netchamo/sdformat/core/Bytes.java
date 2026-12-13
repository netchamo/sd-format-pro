package com.netchamo.sdformat.core;

/** Little-endian helpers. */
final class Bytes {
    private Bytes() {}

    static void u8(byte[] b, int off, int v) { b[off] = (byte) v; }

    static void u16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    static void u32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    static void u64(byte[] b, int off, long v) {
        u32(b, off, v);
        u32(b, off + 4, v >>> 32);
    }

    static int r16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    static long r32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    static long r64(byte[] b, int off) {
        return r32(b, off) | (r32(b, off + 4) << 32);
    }

    static void ascii(byte[] b, int off, String s, int len) {
        for (int i = 0; i < len; i++) b[off + i] = (byte) (i < s.length() ? s.charAt(i) : ' ');
    }

    static String readAscii(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) {
            int c = b[off + i] & 0xFF;
            sb.append(c >= 32 && c < 127 ? (char) c : ' ');
        }
        return sb.toString().trim();
    }

    static long alignUp(long v, long a) {
        return a <= 1 ? v : ((v + a - 1) / a) * a;
    }

    static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }
}
