package com.netchamo.sdformat.core;

import java.io.IOException;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Random;

/** Writes a fresh MBR + FAT16 / FAT32 / exFAT file system to a raw block device. */
public class Formatter {
    private final BlockDevice dev;
    private final Progress p;
    private final byte[] zero;
    private final int chunkBlocks;
    private final long volumeId;

    public Formatter(BlockDevice dev, Progress progress) {
        if (dev.getBlockSize() != 512) {
            throw new IllegalArgumentException("נתמכים רק התקנים עם סקטור של 512 בתים");
        }
        this.dev = dev;
        this.p = progress == null ? Progress.NONE : progress;
        this.chunkBlocks = Math.max(8, Math.min(dev.getMaxTransferBlocks(), 2048));
        this.zero = new byte[chunkBlocks * 512];
        this.volumeId = new Random().nextInt() & 0xFFFFFFFFL;
    }

    public void format(Layout l, FormatOptions o) throws IOException {
        p.log("פריסה: " + l.summary());
        long total = l.deviceSectors;

        if (o.fullErase) {
            zeroRange(0, total, "מחיקה מלאה (כתיבת אפסים)");
        } else {
            p.update("ניקוי אזורי מערכת", 0, 0);
            // Old partition table and anything up to the partition.
            zeroRange(0, Math.max(l.partStart, 1), null);
            // Backup GPT / old backup boot sectors at the end of the card.
            long tail = Math.min(2048, total);
            zeroRange(total - tail, tail, null);
        }

        switch (l.fs) {
            case FAT32: writeFat32(l, o); break;
            case FAT16: writeFat16(l, o); break;
            default: writeExfat(l, o); break;
        }

        if (l.partitionTable) {
            writeMbr(l);
        }
        p.update("שמירת נתונים לכרטיס", 0, 0);
        dev.flush();
        verifyBoot(l);
        p.log("הפירמוט הושלם: " + l.fs.label + ", נפח שמיש " + Layout.human(l.usableBytes()));
    }

    // ------------------------------------------------------------------ helpers

    private void check() throws CancelledException {
        if (p.isCancelled()) throw new CancelledException();
    }

    /** Writes zeros over [lba, lba+count). If stage != null, reports progress. */
    void zeroRange(long lba, long count, String stage) throws IOException {
        long done = 0;
        while (done < count) {
            check();
            int n = (int) Math.min(chunkBlocks, count - done);
            dev.write(lba + done, zero, n);
            done += n;
            if (stage != null) p.update(stage, done, count);
        }
    }

    private void writeSector(long lba, byte[] sector) throws IOException {
        dev.write(lba, sector, 1);
    }

    private void writeRun(long lba, byte[] data) throws IOException {
        int sectors = data.length / 512;
        int done = 0;
        byte[] buf = new byte[chunkBlocks * 512];
        while (done < sectors) {
            int n = Math.min(chunkBlocks, sectors - done);
            System.arraycopy(data, done * 512, buf, 0, n * 512);
            dev.write(lba + done, buf, n);
            done += n;
        }
    }

    private static void bootCode(byte[] bs, int at) {
        // cli; hlt; jmp $-1  — a harmless "not bootable" stub.
        bs[at] = (byte) 0xFA;
        bs[at + 1] = (byte) 0xF4;
        bs[at + 2] = (byte) 0xEB;
        bs[at + 3] = (byte) 0xFD;
        String msg = "Formatted by SD Format Pro - not a bootable disk";
        for (int i = 0; i < msg.length(); i++) bs[at + 8 + i] = (byte) msg.charAt(i);
    }

    public static String fatLabel(String label) {
        StringBuilder sb = new StringBuilder();
        for (char c : label.toUpperCase(java.util.Locale.ROOT).toCharArray()) {
            if (sb.length() >= 11) break;
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || " !#$%&'()-@^_`{}~".indexOf(c) >= 0) sb.append(c);
        }
        String s = sb.toString().trim();
        return s;
    }

    private static int dosDate(Calendar c) {
        return ((c.get(Calendar.YEAR) - 1980) << 9) | ((c.get(Calendar.MONTH) + 1) << 5) | c.get(Calendar.DAY_OF_MONTH);
    }

    private static int dosTime(Calendar c) {
        return (c.get(Calendar.HOUR_OF_DAY) << 11) | (c.get(Calendar.MINUTE) << 5) | (c.get(Calendar.SECOND) / 2);
    }

    private static void labelDirEntry(byte[] dir, String label) {
        Bytes.ascii(dir, 0, label, 11);
        dir[11] = 0x08;
        Calendar c = Calendar.getInstance();
        Bytes.u16(dir, 22, dosTime(c));
        Bytes.u16(dir, 24, dosDate(c));
    }

    // ------------------------------------------------------------------ FAT32

    private void writeFat32(Layout l, FormatOptions o) throws IOException {
        long ps = l.partStart;
        String label = fatLabel(o.label);
        zeroRange(ps, l.reservedSectors, null);
        writeFatTables(l, true);

        // Root directory (cluster 2).
        long root = l.dataStartLba();
        zeroRange(root, l.clusterSectors, null);
        if (!label.isEmpty()) {
            byte[] dir = new byte[512];
            labelDirEntry(dir, label);
            writeSector(root, dir);
        }

        byte[] bs = new byte[512];
        bs[0] = (byte) 0xEB; bs[1] = 0x58; bs[2] = (byte) 0x90;
        Bytes.ascii(bs, 3, "MSWIN4.1", 8);
        Bytes.u16(bs, 11, 512);
        bs[13] = (byte) l.clusterSectors;
        Bytes.u16(bs, 14, (int) l.reservedSectors);
        bs[16] = 2;
        Bytes.u16(bs, 17, 0);
        Bytes.u16(bs, 19, 0);
        bs[21] = (byte) 0xF8;
        Bytes.u16(bs, 22, 0);
        Bytes.u16(bs, 24, 63);
        Bytes.u16(bs, 26, 255);
        Bytes.u32(bs, 28, ps);
        Bytes.u32(bs, 32, l.partSectors);
        Bytes.u32(bs, 36, l.fatSectors);
        Bytes.u16(bs, 40, 0);
        Bytes.u16(bs, 42, 0);
        Bytes.u32(bs, 44, 2);
        Bytes.u16(bs, 48, 1);
        Bytes.u16(bs, 50, 6);
        bs[64] = (byte) 0x80;
        bs[66] = 0x29;
        Bytes.u32(bs, 67, volumeId);
        Bytes.ascii(bs, 71, label.isEmpty() ? "NO NAME" : label, 11);
        Bytes.ascii(bs, 82, "FAT32", 8);
        bootCode(bs, 90);
        bs[510] = 0x55; bs[511] = (byte) 0xAA;

        byte[] fsi = new byte[512];
        Bytes.u32(fsi, 0, 0x41615252L);
        Bytes.u32(fsi, 484, 0x61417272L);
        Bytes.u32(fsi, 488, l.clusterCount - 1);
        Bytes.u32(fsi, 492, 3);
        Bytes.u32(fsi, 508, 0xAA550000L);

        byte[] third = new byte[512];
        third[510] = 0x55; third[511] = (byte) 0xAA;

        p.update("כתיבת רשומת אתחול", 0, 0);
        for (int base : new int[]{6, 0}) { // backup first, main last
            writeSector(ps + base, bs);
            writeSector(ps + base + 1, fsi);
            writeSector(ps + base + 2, third);
        }
    }

    /** Zeroes both FATs and writes their first entries (FAT16 / FAT32). */
    private void writeFatTables(Layout l, boolean fat32) throws IOException {
        long fat0 = l.partStart + l.reservedSectors;
        for (int i = 0; i < 2; i++) {
            final int n = i;
            Progress sub = p;
            long start = fat0 + i * l.fatSectors;
            long done = 0;
            while (done < l.fatSectors) {
                check();
                int c = (int) Math.min(chunkBlocks, l.fatSectors - done);
                dev.write(start + done, zero, c);
                done += c;
                sub.update("כתיבת טבלת FAT " + (n + 1) + "/2", done, l.fatSectors);
            }
            byte[] first = new byte[512];
            if (fat32) {
                Bytes.u32(first, 0, 0x0FFFFFF8L);
                Bytes.u32(first, 4, 0x0FFFFFFFL);
                Bytes.u32(first, 8, 0x0FFFFFFFL); // root directory: end of chain
            } else {
                Bytes.u16(first, 0, 0xFFF8);
                Bytes.u16(first, 2, 0xFFFF);
            }
            writeSector(start, first);
        }
    }

    // ------------------------------------------------------------------ FAT16

    private void writeFat16(Layout l, FormatOptions o) throws IOException {
        long ps = l.partStart;
        String label = fatLabel(o.label);
        zeroRange(ps, l.reservedSectors, null);
        writeFatTables(l, false);
        long root = ps + l.reservedSectors + 2 * l.fatSectors;
        zeroRange(root, l.rootDirSectors, null);
        if (!label.isEmpty()) {
            byte[] dir = new byte[512];
            labelDirEntry(dir, label);
            writeSector(root, dir);
        }

        byte[] bs = new byte[512];
        bs[0] = (byte) 0xEB; bs[1] = 0x3C; bs[2] = (byte) 0x90;
        Bytes.ascii(bs, 3, "MSWIN4.1", 8);
        Bytes.u16(bs, 11, 512);
        bs[13] = (byte) l.clusterSectors;
        Bytes.u16(bs, 14, (int) l.reservedSectors);
        bs[16] = 2;
        Bytes.u16(bs, 17, (int) (l.rootDirSectors * 16));
        if (l.partSectors < 65_536) Bytes.u16(bs, 19, (int) l.partSectors);
        else Bytes.u32(bs, 32, l.partSectors);
        bs[21] = (byte) 0xF8;
        Bytes.u16(bs, 22, (int) l.fatSectors);
        Bytes.u16(bs, 24, 63);
        Bytes.u16(bs, 26, 255);
        Bytes.u32(bs, 28, ps);
        bs[36] = (byte) 0x80;
        bs[38] = 0x29;
        Bytes.u32(bs, 39, volumeId);
        Bytes.ascii(bs, 43, label.isEmpty() ? "NO NAME" : label, 11);
        Bytes.ascii(bs, 54, "FAT16", 8);
        bootCode(bs, 62);
        bs[510] = 0x55; bs[511] = (byte) 0xAA;
        p.update("כתיבת רשומת אתחול", 0, 0);
        writeSector(ps, bs);
    }

    // ------------------------------------------------------------------ exFAT

    private void writeExfat(Layout l, FormatOptions o) throws IOException {
        long ps = l.partStart;
        long spc = l.clusterSectors;
        int cb = l.clusterBytes();

        // Boot regions, FAT and the gap up to the cluster heap.
        zeroRange(ps, l.fatOffset, null);
        long done = 0;
        while (done < l.fatSectors) {
            check();
            int c = (int) Math.min(chunkBlocks, l.fatSectors - done);
            dev.write(ps + l.fatOffset + done, zero, c);
            done += c;
            p.update("כתיבת טבלת FAT", done, l.fatSectors);
        }
        long gapStart = l.fatOffset + l.fatSectors;
        zeroRange(ps + gapStart, l.heapOffset - gapStart, null);

        long bitmapFirst = 2;
        long upcaseFirst = bitmapFirst + l.bitmapClusters;
        long rootFirst = upcaseFirst + l.upcaseClusters;
        long used = l.bitmapClusters + l.upcaseClusters + 1;

        // FAT chains for bitmap, up-case table and root directory.
        long entries = rootFirst + 1;
        byte[] fat = new byte[(int) Bytes.alignUp(entries * 4, 512)];
        Bytes.u32(fat, 0, 0xFFFFFFF8L);
        Bytes.u32(fat, 4, 0xFFFFFFFFL);
        chain(fat, bitmapFirst, l.bitmapClusters);
        chain(fat, upcaseFirst, l.upcaseClusters);
        chain(fat, rootFirst, 1);
        writeRun(ps + l.fatOffset, fat);

        long heap = ps + l.heapOffset;
        // Allocation bitmap.
        zeroRange(heap, l.bitmapClusters * spc, "כתיבת מפת הקצאה");
        byte[] bm = new byte[(int) Bytes.alignUp(Bytes.ceilDiv(used, 8), 512)];
        for (long i = 0; i < used; i++) bm[(int) (i >>> 3)] |= (byte) (1 << (i & 7));
        writeRun(heap, bm);

        // Up-case table.
        byte[] up = UpcaseTable.bytes();
        byte[] upc = new byte[(int) (l.upcaseClusters * cb)];
        System.arraycopy(up, 0, upc, 0, up.length);
        writeRun(heap + (upcaseFirst - 2) * spc, upc);

        // Root directory.
        byte[] root = new byte[cb];
        int e = 0;
        String label = o.label == null ? "" : o.label.trim();
        if (label.length() > 11) label = label.substring(0, 11);
        if (!label.isEmpty()) {
            root[e] = (byte) 0x83;
            root[e + 1] = (byte) label.length();
            for (int i = 0; i < label.length(); i++) Bytes.u16(root, e + 2 + i * 2, label.charAt(i));
            e += 32;
        }
        root[e] = (byte) 0x81;
        Bytes.u32(root, e + 20, bitmapFirst);
        Bytes.u64(root, e + 24, Bytes.ceilDiv(l.clusterCount, 8));
        e += 32;
        root[e] = (byte) 0x82;
        Bytes.u32(root, e + 4, UpcaseTable.CHECKSUM);
        Bytes.u32(root, e + 20, upcaseFirst);
        Bytes.u64(root, e + 24, up.length);
        writeRun(heap + (rootFirst - 2) * spc, root);

        // Boot region (12 sectors), written to the backup copy first and the main copy last.
        byte[][] region = new byte[12][512];
        byte[] bs = region[0];
        bs[0] = (byte) 0xEB; bs[1] = 0x76; bs[2] = (byte) 0x90;
        Bytes.ascii(bs, 3, "EXFAT", 8);
        Bytes.u64(bs, 64, l.partitionTable ? ps : 0);
        Bytes.u64(bs, 72, l.partSectors);
        Bytes.u32(bs, 80, l.fatOffset);
        Bytes.u32(bs, 84, l.fatSectors);
        Bytes.u32(bs, 88, l.heapOffset);
        Bytes.u32(bs, 92, l.clusterCount);
        Bytes.u32(bs, 96, rootFirst);
        Bytes.u32(bs, 100, volumeId);
        Bytes.u16(bs, 104, 0x0100);
        Bytes.u16(bs, 106, 0);
        bs[108] = 9;
        bs[109] = (byte) Integer.numberOfTrailingZeros(l.clusterSectors);
        bs[110] = 1;
        bs[111] = (byte) 0x80;
        bs[112] = (byte) Math.min(100, used * 100 / l.clusterCount);
        bootCode(bs, 120);
        bs[510] = 0x55; bs[511] = (byte) 0xAA;
        for (int i = 1; i <= 8; i++) {
            region[i][510] = 0x55;
            region[i][511] = (byte) 0xAA;
        }
        long sum = 0;
        for (int s = 0; s < 11; s++) {
            for (int i = 0; i < 512; i++) {
                if (s == 0 && (i == 106 || i == 107 || i == 112)) continue;
                sum = ((sum & 1) != 0 ? 0x80000000L : 0) + (sum >>> 1) + (region[s][i] & 0xFF);
                sum &= 0xFFFFFFFFL;
            }
        }
        for (int i = 0; i < 512; i += 4) Bytes.u32(region[11], i, sum);

        p.update("כתיבת רשומת אתחול", 0, 0);
        byte[] all = new byte[12 * 512];
        for (int s = 0; s < 12; s++) System.arraycopy(region[s], 0, all, s * 512, 512);
        writeRun(ps + 12, all);
        writeRun(ps, all);
    }

    private static void chain(byte[] fat, long first, long count) {
        for (long i = 0; i < count; i++) {
            long c = first + i;
            Bytes.u32(fat, (int) (c * 4), i == count - 1 ? 0xFFFFFFFFL : c + 1);
        }
    }

    // ------------------------------------------------------------------ MBR

    private void writeMbr(Layout l) throws IOException {
        byte[] mbr = new byte[512];
        Bytes.u32(mbr, 440, volumeId ^ 0x5A5A5A5AL);
        int e = 446;
        mbr[e] = 0x00;
        chs(mbr, e + 1, l.partStart);
        mbr[e + 4] = (byte) l.mbrType();
        chs(mbr, e + 5, l.partStart + l.partSectors - 1);
        Bytes.u32(mbr, e + 8, l.partStart);
        Bytes.u32(mbr, e + 12, l.partSectors);
        mbr[510] = 0x55;
        mbr[511] = (byte) 0xAA;
        p.update("כתיבת טבלת מחיצות", 0, 0);
        writeSector(0, mbr);
    }

    private static void chs(byte[] b, int off, long lba) {
        long c = lba / (255 * 63);
        long h = (lba / 63) % 255;
        long s = lba % 63 + 1;
        if (c > 1023) { c = 1023; h = 254; s = 63; }
        b[off] = (byte) h;
        b[off + 1] = (byte) (s | ((c >> 2) & 0xC0));
        b[off + 2] = (byte) c;
    }

    private void verifyBoot(Layout l) throws IOException {
        byte[] got = new byte[512];
        dev.read(l.partStart, got, 1);
        boolean ok = (got[510] & 0xFF) == 0x55 && (got[511] & 0xFF) == 0xAA;
        String sig = l.fs == FsType.EXFAT ? Bytes.readAscii(got, 3, 8)
                : l.fs == FsType.FAT32 ? Bytes.readAscii(got, 82, 8) : Bytes.readAscii(got, 54, 8);
        if (!ok || !sig.equalsIgnoreCase(l.fs == FsType.EXFAT ? "EXFAT" : l.fs.label)) {
            throw new IOException("אימות נכשל: רשומת האתחול שנקראה מהכרטיס אינה תואמת. ייתכן שהכרטיס פגום או מזויף.");
        }
        if (l.partitionTable) {
            dev.read(0, got, 1);
            if ((got[450] & 0xFF) != l.mbrType() || Bytes.r32(got, 454) != l.partStart) {
                throw new IOException("אימות טבלת המחיצות נכשל");
            }
        }
        p.log("אימות קריאה-חוזרת עבר בהצלחה");
        Arrays.fill(got, (byte) 0);
    }
}
