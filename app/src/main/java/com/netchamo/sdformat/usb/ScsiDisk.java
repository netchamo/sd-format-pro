package com.netchamo.sdformat.usb;

import android.os.SystemClock;

import com.netchamo.sdformat.core.BlockDevice;

import java.io.IOException;

/** One logical unit (card slot) of a USB card reader, as a raw block device. */
public class ScsiDisk implements BlockDevice {
    /** Blocks per SCSI command: 240 (120KB) is what Linux uses as a universally safe default. */
    private static final int MAX_BLOCKS = 240;

    private final UsbMassStorage ms;
    private final int lun;
    private int blockSize = 512;
    private long blocks;
    public String vendor = "";
    public String product = "";
    public boolean removable;
    public boolean writeProtected;
    public boolean present;

    ScsiDisk(UsbMassStorage ms, int lun) {
        this.ms = ms;
        this.lun = lun;
    }

    public int getLun() {
        return lun;
    }

    /** INQUIRY + wait for media + READ CAPACITY + MODE SENSE. Throws if no card is inserted. */
    public void init() throws IOException {
        byte[] inq = new byte[36];
        try {
            ms.command(lun, new byte[]{0x12, 0, 0, 0, 36, 0}, inq, 36, true);
            removable = (inq[1] & 0x80) != 0;
            vendor = ascii(inq, 8, 8);
            product = ascii(inq, 16, 16);
        } catch (UsbMassStorage.CheckCondition e) {
            senseError();
        }

        IOException last = null;
        for (int i = 0; i < 20; i++) {
            try {
                ms.command(lun, new byte[6], null, 0, false); // TEST UNIT READY
                last = null;
                break;
            } catch (UsbMassStorage.CheckCondition e) {
                try {
                    senseError();
                } catch (NoMediumException nm) {
                    if (i >= 3) throw nm;
                    last = nm;
                } catch (IOException other) {
                    last = other;
                }
                SystemClock.sleep(150);
            }
        }
        if (last != null) throw last;
        present = true;

        byte[] cap = new byte[8];
        retry(new byte[]{0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0}, cap, 8, true);
        long lastLba = u32be(cap, 0);
        blockSize = (int) u32be(cap, 4);
        if (lastLba == 0xFFFFFFFFL) {
            byte[] cap16 = new byte[32];
            byte[] cdb = new byte[16];
            cdb[0] = (byte) 0x9E;
            cdb[1] = 0x10;
            cdb[13] = 32;
            retry(cdb, cap16, 32, true);
            lastLba = (u32be(cap16, 0) << 32) | u32be(cap16, 4);
            blockSize = (int) u32be(cap16, 8);
        }
        blocks = lastLba + 1;

        // MODE SENSE(6): WP bit in the device-specific parameter.
        try {
            byte[] ms6 = new byte[192];
            ms.command(lun, new byte[]{0x1A, 0, 0x3F, 0, (byte) 192, 0}, ms6, 192, true);
            writeProtected = (ms6[2] & 0x80) != 0;
        } catch (IOException ignored) {
            // many readers do not implement it; not fatal
        }
    }

    private void retry(byte[] cdb, byte[] data, int len, boolean in) throws IOException {
        for (int i = 0; ; i++) {
            try {
                ms.command(lun, cdb, data, len, in);
                return;
            } catch (UsbMassStorage.CheckCondition e) {
                try {
                    senseError();
                } catch (UnitAttention ua) {
                    if (i < 3) continue;
                    throw ua;
                }
                return;
            }
        }
    }

    static class NoMediumException extends IOException {
        NoMediumException() {
            super("אין כרטיס בחריץ");
        }
    }

    static class UnitAttention extends IOException {
        UnitAttention() {
            super("הכרטיס הוחלף – נסה שוב");
        }
    }

    /** Reads sense data and throws the matching, human-readable error. Returns only if the sense says "no error". */
    private void senseError() throws IOException {
        byte[] s = new byte[18];
        try {
            ms.command(lun, new byte[]{0x03, 0, 0, 0, 18, 0}, s, 18, true);
        } catch (UsbMassStorage.CheckCondition e) {
            throw new IOException("שגיאה לא ידועה מהקורא");
        }
        int key = s[2] & 0x0F;
        int asc = s[12] & 0xFF;
        int ascq = s[13] & 0xFF;
        if (key == 0 || key == 1) return;
        if (asc == 0x3A) throw new NoMediumException();
        if (key == 6) throw new UnitAttention();
        if (key == 7 || asc == 0x27) {
            writeProtected = true;
            throw new IOException("הכרטיס מוגן מכתיבה – הזז את מתג הנעילה בצד הכרטיס (או במתאם) למצב פתוח");
        }
        if (key == 2 && asc == 0x04) throw new IOException("הכרטיס עדיין לא מוכן – נסה שוב בעוד רגע");
        if (key == 3) throw new IOException(String.format("שגיאת מדיה בכרטיס (ASC %02X/%02X) – ייתכן שהכרטיס פגום", asc, ascq));
        if (key == 4) throw new IOException("שגיאת חומרה בקורא או בכרטיס");
        if (key == 5) throw new IOException(String.format("הקורא דחה את הפקודה (ASC %02X/%02X)", asc, ascq));
        throw new IOException(String.format("שגיאת SCSI: key %X, ASC %02X/%02X", key, asc, ascq));
    }

    // ------------------------------------------------------------------ BlockDevice

    @Override public int getBlockSize() { return blockSize; }
    @Override public long getBlockCount() { return blocks; }
    @Override public int getMaxTransferBlocks() { return MAX_BLOCKS; }

    @Override
    public void read(long lba, byte[] buf, int count) throws IOException {
        transfer(lba, buf, count, true);
    }

    @Override
    public void write(long lba, byte[] buf, int count) throws IOException {
        if (writeProtected) throw new IOException("הכרטיס מוגן מכתיבה – הזז את מתג הנעילה בצד הכרטיס למצב פתוח");
        transfer(lba, buf, count, false);
    }

    private void transfer(long lba, byte[] buf, int count, boolean in) throws IOException {
        if (lba < 0 || lba + count > blocks) throw new IOException("כתובת מחוץ לטווח הכרטיס");
        int done = 0;
        byte[] tmp = null;
        while (done < count) {
            int n = Math.min(MAX_BLOCKS, count - done);
            long a = lba + done;
            byte[] cdb;
            if (a + n <= 0xFFFFFFFFL) {
                cdb = new byte[10];
                cdb[0] = (byte) (in ? 0x28 : 0x2A);
                be32(cdb, 2, a);
                cdb[7] = (byte) (n >> 8);
                cdb[8] = (byte) n;
            } else {
                cdb = new byte[16];
                cdb[0] = (byte) (in ? 0x88 : 0x8A);
                be32(cdb, 2, a >>> 32);
                be32(cdb, 6, a);
                be32(cdb, 10, n);
            }
            int len = n * blockSize;
            byte[] data;
            if (done == 0 && n == count) {
                data = buf;
            } else {
                if (tmp == null || tmp.length < len) tmp = new byte[MAX_BLOCKS * blockSize];
                data = tmp;
                if (!in) System.arraycopy(buf, done * blockSize, data, 0, len);
            }
            runRw(cdb, data, len, in);
            if (in && data != buf) System.arraycopy(data, 0, buf, done * blockSize, len);
            done += n;
        }
    }

    private void runRw(byte[] cdb, byte[] data, int len, boolean in) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                ms.command(lun, cdb, data, len, in);
                return;
            } catch (UsbMassStorage.CheckCondition e) {
                try {
                    senseError();
                    return;
                } catch (UnitAttention ua) {
                    if (attempt >= 2) throw ua;
                }
            } catch (IOException io) {
                if (attempt >= 1) throw io;
                SystemClock.sleep(100);
            }
        }
    }

    @Override
    public void flush() {
        try {
            ms.command(lun, new byte[]{0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0}, null, 0, false);
        } catch (IOException ignored) {
            // SYNCHRONIZE CACHE is optional for card readers
        }
    }

    @Override
    public String describe() {
        String s = (vendor + " " + product).trim();
        return s.isEmpty() ? "חריץ " + (lun + 1) : s;
    }

    private static String ascii(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) {
            int c = b[off + i] & 0xFF;
            sb.append(c >= 32 && c < 127 ? (char) c : ' ');
        }
        return sb.toString().trim();
    }

    private static long u32be(byte[] b, int o) {
        return ((b[o] & 0xFFL) << 24) | ((b[o + 1] & 0xFFL) << 16) | ((b[o + 2] & 0xFFL) << 8) | (b[o + 3] & 0xFFL);
    }

    private static void be32(byte[] b, int o, long v) {
        b[o] = (byte) (v >>> 24);
        b[o + 1] = (byte) (v >>> 16);
        b[o + 2] = (byte) (v >>> 8);
        b[o + 3] = (byte) v;
    }
}
