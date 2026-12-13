package com.netchamo.sdformat.core;

import java.io.IOException;
import java.util.Locale;
import java.util.Random;

/**
 * Destructive card test: writes address-stamped pseudo-random data, reads it back and compares.
 * Finds fake-capacity cards (addresses that wrap around), bad sectors, and measures real speed.
 */
public class SurfaceTest {
    public enum Mode {
        QUICK("מהירה – 64 אזורים לאורך הכרטיס"),
        FULL("מלאה – כל סקטור בכרטיס");

        public final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    public static class Result {
        public long testedSectors;
        public long badSectors;
        public long firstBadLba = -1;
        public double writeMBps;
        public double readMBps;
        public long deviceSectors;
        /** Smallest address distance at which data from one place showed up at another (fake cards). */
        public long aliasSectors = -1;

        public boolean fake() {
            return aliasSectors > 0;
        }

        public boolean passed() {
            return badSectors == 0;
        }

        public String text() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "נבדקו %s · כתיבה %.1f MB/s · קריאה %.1f MB/s",
                    Layout.human(testedSectors * 512), writeMBps, readMBps));
            if (passed()) {
                sb.append("\nתקין: כל הנתונים נקראו חזרה בדיוק כפי שנכתבו.");
            } else {
                sb.append(String.format(Locale.US, "\nנמצאו %,d סקטורים פגומים. הראשון בכתובת %,d (%s מתחילת הכרטיס).",
                        badSectors, firstBadLba, Layout.human(firstBadLba * 512)));
                if (fake()) {
                    sb.append("\nכרטיס מזויף! נתונים שנכתבו לסוף הכרטיס הופיעו בתחילתו. הנפח האמיתי הוא בערך ")
                            .append(Layout.human(aliasSectors * 512)).append(" ולא ").append(Layout.human(deviceSectors * 512)).append(".");
                }
            }
            sb.append("\nהבדיקה מחקה את הכרטיס – יש לפרמט אותו עכשיו.");
            return sb.toString();
        }
    }

    private final BlockDevice dev;
    private final Progress p;
    private final int chunk;
    private final long seed = new Random().nextLong();

    public SurfaceTest(BlockDevice dev, Progress progress) {
        this.dev = dev;
        this.p = progress == null ? Progress.NONE : progress;
        this.chunk = Math.max(8, Math.min(dev.getMaxTransferBlocks(), 2048));
    }

    public Result run(Mode mode) throws IOException {
        long total = dev.getBlockCount();
        long[][] regions;
        if (mode == Mode.FULL) {
            regions = new long[][]{{0, total}};
        } else {
            int n = 64;
            long size = Math.min(8192, total / n); // 4MB each
            regions = new long[n][];
            for (int i = 0; i < n; i++) {
                long start = i == n - 1 ? total - size : (total / n) * i;
                regions[i] = new long[]{start, size};
            }
        }
        long sum = 0;
        for (long[] r : regions) sum += r[1];

        Result res = new Result();
        res.deviceSectors = total;
        res.testedSectors = sum;
        byte[] buf = new byte[chunk * 512];
        byte[] expect = new byte[chunk * 512];

        long t0 = System.nanoTime();
        long done = 0;
        for (long[] r : regions) {
            for (long off = 0; off < r[1]; ) {
                if (p.isCancelled()) throw new CancelledException();
                int n = (int) Math.min(chunk, r[1] - off);
                fill(buf, r[0] + off, n);
                dev.write(r[0] + off, buf, n);
                off += n;
                done += n;
                p.update("שלב 1/2 – כתיבת נתוני בדיקה", done, sum);
            }
        }
        dev.flush();
        res.writeMBps = mbps(sum, System.nanoTime() - t0);

        t0 = System.nanoTime();
        done = 0;
        for (long[] r : regions) {
            for (long off = 0; off < r[1]; ) {
                if (p.isCancelled()) throw new CancelledException();
                int n = (int) Math.min(chunk, r[1] - off);
                try {
                    dev.read(r[0] + off, buf, n);
                    fill(expect, r[0] + off, n);
                    for (int s = 0; s < n; s++) {
                        if (!same(buf, expect, s * 512)) {
                            long lba = r[0] + off + s;
                            bad(res, lba);
                            long alias = aliasOf(buf, s * 512, lba);
                            if (alias > 0 && (res.aliasSectors < 0 || alias < res.aliasSectors)) res.aliasSectors = alias;
                        }
                    }
                } catch (IOException e) {
                    for (int s = 0; s < n; s++) bad(res, r[0] + off + s);
                    p.log("שגיאת קריאה בכתובת " + (r[0] + off) + ": " + e.getMessage());
                }
                off += n;
                done += n;
                p.update("שלב 2/2 – קריאה ואימות", done, sum);
            }
        }
        res.readMBps = mbps(sum, System.nanoTime() - t0);
        p.log(res.text());
        return res;
    }

    /** If the sector holds a valid stamp of a higher address, returns the distance, else -1. */
    private long aliasOf(byte[] buf, int off, long lba) {
        long stamp = Bytes.r64(buf, off);
        if (stamp <= lba || stamp >= dev.getBlockCount()) return -1;
        byte[] t = new byte[512];
        fill(t, stamp, 1);
        for (int i = 0; i < 512; i++) if (t[i] != buf[off + i]) return -1;
        return stamp - lba;
    }

    private static void bad(Result r, long lba) {
        r.badSectors++;
        if (r.firstBadLba < 0 || lba < r.firstBadLba) r.firstBadLba = lba;
    }

    private static double mbps(long sectors, long nanos) {
        return nanos <= 0 ? 0 : (sectors * 512.0 / 1e6) / (nanos / 1e9);
    }

    private static boolean same(byte[] a, byte[] b, int off) {
        for (int i = off; i < off + 512; i++) if (a[i] != b[i]) return false;
        return true;
    }

    /** Each sector: its own LBA, then xorshift noise seeded by (seed, LBA). */
    private void fill(byte[] buf, long lba, int n) {
        for (int s = 0; s < n; s++) {
            int o = s * 512;
            long a = lba + s;
            Bytes.u64(buf, o, a);
            long x = seed ^ (a * 0x9E3779B97F4A7C15L);
            if (x == 0) x = 1;
            for (int i = 8; i < 512; i += 8) {
                x ^= x << 13;
                x ^= x >>> 7;
                x ^= x << 17;
                Bytes.u64(buf, o + i, x);
            }
        }
    }
}
