package com.netchamo.sdformat.core;

import java.io.IOException;

public class CancelledException extends IOException {
    public CancelledException() {
        super("הפעולה בוטלה");
    }
}
