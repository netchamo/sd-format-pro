package com.netchamo.sdformat.core;

import java.util.Locale;

/** The computed on-disk geometry of a format operation. Build it with {@link #plan}. */
public class Layout {
    public FsType fs;
    public long deviceSectors;
    public long boundaryUnit;
    public boolean partitionTable;
    public long partStart;
    public long partSectors;
    public int clusterSectors;
    public long clusterCount;

    // FAT
    public long reservedSectors;
    public long fatSectors;
    public long rootDirSectors;   // FAT16 only
    // exFAT
    public long fatOffset;
    public long heapOffset;
    public long bitmapClusters;
    public long upcaseClusters;

    public int clusterBytes() {
        return clusterSectors * 512;
    }

    /** First data sector (absolute LBA). */
    public long dataStartLba() {
        if (fs == FsType.EXFAT) return partStart + heapOffset;
        return partStart + reservedSectors + 2 * fatSectors + rootDirSectors;
    }

    public long usableBytes() {
        return clusterCount * (long) clusterBytes();
    }

    public int mbrType() {
        switch (fs) {
            case EXFAT: return 0x07;
            case FAT32: return 0x0C;
            default: return partSectors < 65_536 ? 0x04 : 0x06;
        }
    }

    public String summary() {
        return String.format(Locale.US,
                "%s · cluster %s · partition @%d (%s) · %,d clusters · data @%d (%s aligned)",
                fs.label, human(clusterBytes()), partStart, partitionTable ? "MBR" : "no MBR",
                clusterCount, dataStartLba(), dataStartLba() % boundaryUnit == 0 ? "" : "NOT ");
    }

    public static String human(long bytes) {
        if (bytes >= 1L << 40) return String.format(Locale.US, "%.2fTB", bytes / (double) (1L << 40));
        if (bytes >= 1L << 30) return String.format(Locale.US, "%.1fGB", bytes / (double) (1L << 30));
        if (bytes >= 1L << 20) return String.format(Locale.US, "%.0fMB", bytes / (double) (1L << 20));
        if (bytes >= 1024) return (bytes / 1024) + "KB";
        return bytes + "B";
    }

    // ------------------------------------------------------------------ planning

    public static Layout plan(long deviceSectors, FormatOptions o) {
        if (deviceSectors < 8192) throw new IllegalArgumentException("הכרטיס קטן מדי (פחות מ-4MB)");
        if (deviceSectors > 0xFFFFFFFFL && o.partitionTable) {
            throw new IllegalArgumentException("כרטיס מעל 2TB לא נתמך בטבלת MBR");
        }
        Layout l = new Layout();
        l.fs = o.fs;
        l.deviceSectors = deviceSectors;
        l.partitionTable = o.partitionTable;
        l.boundaryUnit = o.align == FormatOptions.Align.SD_SPEC
                ? SdSpec.boundaryUnit(deviceSectors, o.fs) : o.align.sectors;
        if (o.fs == FsType.FAT32 && l.boundaryUnit > 32_768) l.boundaryUnit = 32_768;

        l.partStart = o.partitionTable ? Math.max(l.boundaryUnit, 63) : 0;
        if (o.partitionTable && l.partStart % l.boundaryUnit != 0) l.partStart = Bytes.alignUp(l.partStart, l.boundaryUnit);
        long avail = deviceSectors - l.partStart;
        if (o.maxPartitionBytes > 0) {
            long max = o.maxPartitionBytes / 512;
            if (max < avail) avail = max - (max % l.boundaryUnit);
        }
        l.partSectors = avail;

        boolean auto = o.clusterBytes <= 0;
        int cluster = auto ? SdSpec.defaultCluster(l.partSectors, o.fs) : o.clusterBytes;
        if (Integer.bitCount(cluster) != 1 || cluster < 512) throw new IllegalArgumentException("גודל cluster לא חוקי");

        IllegalArgumentException last = null;
        // With an automatic cluster size, walk to a size that gives a legal cluster count.
        for (int attempt = 0; attempt < 12; attempt++) {
            try {
                l.clusterSectors = cluster / 512;
                switch (o.fs) {
                    case FAT32: planFat32(l); break;
                    case FAT16: planFat16(l); break;
                    default: planExfat(l); break;
                }
                return l;
            } catch (ClusterCountException e) {
                last = e;
                if (!auto) break;
                if (e.tooMany) {
                    if (cluster >= (o.fs == FsType.EXFAT ? 32 << 20 : 65536)) break;
                    cluster <<= 1;
                } else {
                    if (cluster <= 512) break;
                    cluster >>= 1;
                }
            }
        }
        throw last;
    }

    static class ClusterCountException extends IllegalArgumentException {
        final boolean tooMany;

        ClusterCountException(String msg, boolean tooMany) {
            super(msg);
            this.tooMany = tooMany;
        }
    }

    private static void planFat32(Layout l) {
        long spc = l.clusterSectors;
        long f = fatSize(l.partSectors - 32, spc, 128, 0);
        long dataStart = l.partStart + 32 + 2 * f;
        long res = Bytes.alignUp(dataStart, l.boundaryUnit) - l.partStart - 2 * f;
        if (res > 65_535) throw new IllegalArgumentException("יישור גדול מדי ל-FAT32");
        l.reservedSectors = res;
        l.fatSectors = f;
        l.rootDirSectors = 0;
        l.clusterCount = (l.partSectors - res - 2 * f) / spc;
        if (l.clusterCount < 65_525) {
            throw new ClusterCountException("FAT32 דורש לפחות 65,525 clusters – בחר cluster קטן יותר או FAT16", false);
        }
        if (l.clusterCount > 0x0FFFFFF5L - 2) {
            throw new ClusterCountException("יותר מדי clusters ל-FAT32 – בחר cluster גדול יותר", true);
        }
    }

    private static void planFat16(Layout l) {
        long spc = l.clusterSectors;
        long root = 32; // 512 entries
        long f = fatSize(l.partSectors - 1 - root, spc, 256, 0);
        long dataStart = l.partStart + 1 + 2 * f + root;
        long res = Bytes.alignUp(dataStart, l.boundaryUnit) - l.partStart - 2 * f - root;
        l.reservedSectors = res;
        l.fatSectors = f;
        l.rootDirSectors = root;
        l.clusterCount = (l.partSectors - res - 2 * f - root) / spc;
        if (l.clusterCount < 4_085) throw new ClusterCountException("מעט מדי clusters ל-FAT16 – בחר cluster קטן יותר", false);
        if (l.clusterCount > 65_524) throw new ClusterCountException("FAT16 מוגבל ל-4GB – בחר FAT32 או cluster גדול יותר", true);
        if (f > 0xFFFF) throw new ClusterCountException("FAT16 גדול מדי", true);
    }

    private static void planExfat(Layout l) {
        long spc = l.clusterSectors;
        long bu = l.boundaryUnit;
        long fatOffset = Math.max(24, bu / 2);
        if (fatOffset < 24) fatOffset = 24;
        long f = 1;
        long heap;
        long clusters;
        for (int i = 0; ; i++) {
            heap = Bytes.alignUp(fatOffset + f, bu);
            clusters = (l.partSectors - heap) / spc;
            long need = Bytes.ceilDiv((clusters + 2) * 4, 512);
            if (need <= f || i > 64) break;
            f = need;
        }
        if (clusters < 16) throw new ClusterCountException("מעט מדי clusters – בחר cluster קטן יותר", false);
        if (clusters > 0xFFFFFFF5L) throw new ClusterCountException("יותר מדי clusters – בחר cluster גדול יותר", true);
        l.fatOffset = fatOffset;
        l.fatSectors = f;
        l.heapOffset = heap;
        l.clusterCount = clusters;
        long cb = (long) spc * 512;
        l.bitmapClusters = Bytes.ceilDiv(Bytes.ceilDiv(clusters, 8), cb);
        l.upcaseClusters = Bytes.ceilDiv(UpcaseTable.LENGTH, cb);
        if (l.bitmapClusters + l.upcaseClusters + 1 > clusters) {
            throw new ClusterCountException("הכרטיס קטן מדי ל-exFAT בגודל cluster זה", false);
        }
    }

    /** Smallest FAT (in sectors) that covers every cluster of the remaining area. */
    private static long fatSize(long areaAfterReserved, long spc, int entriesPerSector, long extra) {
        long f = 1;
        for (int i = 0; i < 64; i++) {
            long clusters = (areaAfterReserved - 2 * f - extra) / spc;
            long need = Bytes.ceilDiv(clusters + 2, entriesPerSector);
            if (need <= f) break;
            f = need;
        }
        return f;
    }
}
