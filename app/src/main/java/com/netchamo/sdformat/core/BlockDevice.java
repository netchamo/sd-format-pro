package com.netchamo.sdformat.core;

import java.io.IOException;

/** A raw block device (a whole card, sector-addressed). */
public interface BlockDevice {
    int getBlockSize();

    long getBlockCount();

    /** Reads {@code count} blocks starting at {@code lba} into buf at offset 0. */
    void read(long lba, byte[] buf, int count) throws IOException;

    /** Writes {@code count} blocks from buf (offset 0) starting at {@code lba}. */
    void write(long lba, byte[] buf, int count) throws IOException;

    /** Largest number of blocks a single read/write call should carry. */
    int getMaxTransferBlocks();

    void flush() throws IOException;

    String describe();
}
