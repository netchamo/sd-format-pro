package com.netchamo.sdformat.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reads the current partition table and file system of a card (read-only). */
public final class Inspector {
    private Inspector() {}

    public static class Partition {
        public int index;
        public int type;
        public long start;
        public long sectors;
        public String fs = "לא מזוהה";
        public String label = "";
        public long clusterBytes;

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("מחיצה ").append(index).append(": ").append(fs);
            if (clusterBytes > 0) sb.append(" · cluster ").append(Layout.human(clusterBytes));
            sb.append(" · ").append(Layout.human(sectors * 512));
            if (!label.isEmpty()) sb.append(" · ‏\"").append(label).append("\"");
            return sb.toString();
        }
    }

    public static class Report {
        public String scheme = "ריק / לא מזוהה";
        public final List<Partition> partitions = new ArrayList<>();

        public String text() {
            StringBuilder sb = new StringBuilder("טבלה: ").append(scheme);
            for (Partition p : partitions) sb.append('\n').append(p);
            return sb.toString();
        }
    }

    public static Report inspect(BlockDevice dev) throws IOException {
        Report r = new Report();
        byte[] s = new byte[512];
        dev.read(0, s, 1);
        if ((s[510] & 0xFF) != 0x55 || (s[511] & 0xFF) != 0xAA) return r;

        // A boot sector at LBA 0 means "superfloppy" (no partition table).
        Partition whole = new Partition();
        whole.index = 0;
        whole.start = 0;
        whole.sectors = dev.getBlockCount();
        if (detectFs(s, whole)) {
            r.scheme = "ללא טבלת מחיצות";
            r.partitions.add(whole);
            return r;
        }

        r.scheme = "MBR";
        for (int i = 0; i < 4; i++) {
            int e = 446 + i * 16;
            int type = s[e + 4] & 0xFF;
            if (type == 0) continue;
            if (type == 0xEE) {
                r.scheme = "GPT";
                continue;
            }
            Partition p = new Partition();
            p.index = i + 1;
            p.type = type;
            p.start = Bytes.r32(s, e + 8);
            p.sectors = Bytes.r32(s, e + 12);
            if (p.start > 0 && p.start < dev.getBlockCount()) {
                byte[] b = new byte[512];
                dev.read(p.start, b, 1);
                detectFs(b, p);
                if (p.fs.equals("exFAT")) readExfatLabel(dev, p, b);
            }
            r.partitions.add(p);
        }
        return r;
    }

    private static boolean detectFs(byte[] b, Partition p) {
        if ((b[510] & 0xFF) != 0x55 || (b[511] & 0xFF) != 0xAA) return false;
        String oem = Bytes.readAscii(b, 3, 8);
        if (oem.equals("EXFAT")) {
            p.fs = "exFAT";
            p.clusterBytes = 512L << (b[109] & 0xFF);
            return true;
        }
        if (oem.equals("NTFS")) {
            p.fs = "NTFS";
            return true;
        }
        int bps = Bytes.r16(b, 11);
        int spc = b[13] & 0xFF;
        if (bps != 512 || spc == 0 || Integer.bitCount(spc) != 1) return false;
        if (Bytes.readAscii(b, 82, 8).startsWith("FAT32")) {
            p.fs = "FAT32";
            p.label = Bytes.readAscii(b, 71, 11);
        } else if (Bytes.readAscii(b, 54, 8).startsWith("FAT1")) {
            p.fs = Bytes.readAscii(b, 54, 8);
            p.label = Bytes.readAscii(b, 43, 11);
        } else {
            return false;
        }
        if (p.label.equals("NO NAME")) p.label = "";
        p.clusterBytes = (long) bps * spc;
        return true;
    }

    private static void readExfatLabel(BlockDevice dev, Partition p, byte[] bs) {
        try {
            long heap = Bytes.r32(bs, 88);
            long rootCluster = Bytes.r32(bs, 96);
            int spcShift = bs[109] & 0xFF;
            long lba = p.start + heap + ((rootCluster - 2) << spcShift);
            byte[] d = new byte[512];
            dev.read(lba, d, 1);
            for (int e = 0; e < 512; e += 32) {
                if ((d[e] & 0xFF) == 0x83) {
                    int n = Math.min(11, d[e + 1] & 0xFF);
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < n; i++) sb.append((char) Bytes.r16(d, e + 2 + i * 2));
                    p.label = sb.toString();
                    return;
                }
                if (d[e] == 0) return;
            }
        } catch (IOException ignored) {
            // label is cosmetic
        }
    }
}
