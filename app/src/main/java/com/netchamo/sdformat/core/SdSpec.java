package com.netchamo.sdformat.core;

/**
 * Card classes and the layout parameters recommended by the SD Association file-system
 * specification (the layout used by the official SD Memory Card Formatter).
 */
public final class SdSpec {
    private SdSpec() {}

    public static final long GB = 1000L * 1000 * 1000;
    /** Largest SDHC card: 32 GiB worth of 512-byte sectors. */
    public static final long SDHC_MAX_SECTORS = 67_108_864L;
    /** SDSC cards are at most 2 GB (4 GB non-standard ones exist). */
    static final long SDSC_MAX_SECTORS = 4_194_304L + 65_536L;

    public enum CardClass {
        SDSC("SD (עד 2GB)"),
        SDHC("SDHC (4–32GB)"),
        SDXC("SDXC (מעל 32GB)");

        public final String label;

        CardClass(String label) {
            this.label = label;
        }
    }

    public static CardClass classify(long sectors) {
        if (sectors <= SDSC_MAX_SECTORS) return CardClass.SDSC;
        if (sectors <= SDHC_MAX_SECTORS) return CardClass.SDHC;
        return CardClass.SDXC;
    }

    /** File system the SD specification assigns to a card of this size. */
    public static FsType recommendedFs(long sectors) {
        switch (classify(sectors)) {
            case SDSC: return FsType.FAT16;
            case SDHC: return FsType.FAT32;
            default: return FsType.EXFAT;
        }
    }

    /** Boundary unit (erase-block alignment) in sectors. */
    public static long boundaryUnit(long sectors, FsType fs) {
        if (fs == FsType.EXFAT && sectors > SDHC_MAX_SECTORS) {
            if (sectors <= 268_435_456L) return 32_768;      // <=128GB: 16MB
            if (sectors <= 1_073_741_824L) return 65_536;    // <=512GB: 32MB
            return 131_072;                                  // up to 2TB: 64MB
        }
        if (sectors <= SDSC_MAX_SECTORS) {
            if (sectors <= 131_072L) return 32;              // <=64MB: 16KB
            if (sectors <= 524_288L) return 64;              // <=256MB: 32KB
            if (sectors <= 2_097_152L) return 128;           // <=1GB: 64KB
            return 256;                                      // <=2GB: 128KB
        }
        return 8192;                                         // 4MB
    }

    /** Default cluster size in bytes for a file system on a card of this size. */
    public static int defaultCluster(long sectors, FsType fs) {
        switch (fs) {
            case FAT16:
                if (sectors <= 32_768L) return 2048;         // 16MB
                if (sectors <= 131_072L) return 8192;        // 64MB
                if (sectors <= 524_288L) return 16384;       // 256MB
                if (sectors <= 4_194_304L) return 32768;     // 2GB
                return 65536;
            case FAT32:
                if (sectors <= 1_048_576L) return 4096;      // <=512MB
                if (sectors <= 4_194_304L) return 16384;     // <=2GB
                return 32768;                                // SDHC and up (also best for mixers)
            case EXFAT:
            default:
                if (sectors <= 524_288L) return 4096;
                if (sectors <= SDHC_MAX_SECTORS) return 32768;
                if (sectors <= 268_435_456L) return 131072;
                if (sectors <= 1_073_741_824L) return 262144;
                return 524288;
        }
    }
}
