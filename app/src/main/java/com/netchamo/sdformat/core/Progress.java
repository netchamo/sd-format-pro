package com.netchamo.sdformat.core;

/** Progress sink for long operations. Implementations must be thread-safe. */
public interface Progress {
    /** @param stage human-readable stage text, @param done units done, @param total total units (0 = unknown). */
    void update(String stage, long done, long total);

    void log(String line);

    boolean isCancelled();

    Progress NONE = new Progress() {
        @Override public void update(String stage, long done, long total) {}
        @Override public void log(String line) {}
        @Override public boolean isCancelled() { return false; }
    };
}
