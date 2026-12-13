package com.netchamo.sdformat.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Block device backed by an image file (used for desktop tests). */
public class FileBlockDevice implements BlockDevice {
    private final RandomAccessFile raf;
    private final long blocks;

    public FileBlockDevice(File f) throws IOException {
        raf = new RandomAccessFile(f, "rw");
        blocks = raf.length() / 512;
    }

    @Override public int getBlockSize() { return 512; }
    @Override public long getBlockCount() { return blocks; }
    @Override public int getMaxTransferBlocks() { return 2048; }

    @Override
    public synchronized void read(long lba, byte[] buf, int count) throws IOException {
        check(lba, count);
        raf.seek(lba * 512);
        raf.readFully(buf, 0, count * 512);
    }

    @Override
    public synchronized void write(long lba, byte[] buf, int count) throws IOException {
        check(lba, count);
        raf.seek(lba * 512);
        raf.write(buf, 0, count * 512);
    }

    private void check(long lba, int count) throws IOException {
        if (lba < 0 || count < 0 || lba + count > blocks) throw new IOException("out of range " + lba + "+" + count);
    }

    @Override public void flush() throws IOException { raf.getFD().sync(); }
    @Override public String describe() { return "image"; }

    public void close() throws IOException { raf.close(); }
}
