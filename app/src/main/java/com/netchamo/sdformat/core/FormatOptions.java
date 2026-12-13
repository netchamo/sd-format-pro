package com.netchamo.sdformat.core;

/** Everything the user chose for a format operation. */
public class FormatOptions {
    public enum Align {
        SD_SPEC("תקן SD (לפי נפח)", 0),
        MIB_4("4MB", 8192),
        MIB_1("1MB", 2048);

        public final String label;
        public final long sectors;

        Align(String label, long sectors) {
            this.label = label;
            this.sectors = sectors;
        }
    }

    public FsType fs = FsType.FAT32;
    /** Cluster size in bytes, 0 = automatic. */
    public int clusterBytes = 0;
    public String label = "";
    public Align align = Align.SD_SPEC;
    /** true = MBR with one partition (what cameras and mixers expect); false = whole-device "superfloppy". */
    public boolean partitionTable = true;
    /** Max partition size in bytes, 0 = use whole card. */
    public long maxPartitionBytes = 0;
    /** Overwrite every sector with zeros before writing the file system. */
    public boolean fullErase = false;

    public FormatOptions copy() {
        FormatOptions o = new FormatOptions();
        o.fs = fs;
        o.clusterBytes = clusterBytes;
        o.label = label;
        o.align = align;
        o.partitionTable = partitionTable;
        o.maxPartitionBytes = maxPartitionBytes;
        o.fullErase = fullErase;
        return o;
    }
}
