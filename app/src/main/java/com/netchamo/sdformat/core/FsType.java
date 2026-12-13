package com.netchamo.sdformat.core;

public enum FsType {
    FAT16("FAT16"),
    FAT32("FAT32"),
    EXFAT("exFAT");

    public final String label;

    FsType(String label) {
        this.label = label;
    }
}
