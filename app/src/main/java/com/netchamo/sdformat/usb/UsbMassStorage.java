package com.netchamo.sdformat.usb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal USB Mass Storage (Bulk-Only Transport) + SCSI block driver over the Android USB host API.
 * Gives raw sector access to a card reader without root, which is what makes real formatting possible.
 */
public class UsbMassStorage {
    private static final int CBW_SIGNATURE = 0x43425355;
    private static final int CSW_SIGNATURE = 0x53425355;
    private static final int TIMEOUT = 20_000;

    private final UsbDevice device;
    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in;
    private final UsbEndpoint out;
    private final int maxBulk;
    private int tag = 1;
    private boolean closed;

    private UsbMassStorage(UsbDevice device, UsbDeviceConnection conn, UsbInterface intf, UsbEndpoint in, UsbEndpoint out) {
        this.device = device;
        this.conn = conn;
        this.intf = intf;
        this.in = in;
        this.out = out;
        this.maxBulk = Build.VERSION.SDK_INT >= 28 ? 1 << 20 : 16_384;
    }

    /** True if the device exposes a SCSI / bulk-only mass-storage interface. */
    public static UsbInterface findInterface(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE
                    && f.getInterfaceSubclass() == 6 && f.getInterfaceProtocol() == 0x50) {
                return f;
            }
        }
        return null;
    }

    public static UsbMassStorage open(UsbManager manager, UsbDevice d) throws IOException {
        UsbInterface f = findInterface(d);
        if (f == null) throw new IOException("ההתקן אינו קורא כרטיסים / התקן אחסון USB");
        UsbEndpoint epIn = null, epOut = null;
        for (int i = 0; i < f.getEndpointCount(); i++) {
            UsbEndpoint e = f.getEndpoint(i);
            if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (e.getDirection() == UsbConstants.USB_DIR_IN) epIn = e;
            else epOut = e;
        }
        if (epIn == null || epOut == null) throw new IOException("לא נמצאו נקודות קצה מסוג Bulk");
        UsbDeviceConnection c = manager.openDevice(d);
        if (c == null) throw new IOException("פתיחת ההתקן נכשלה (אין הרשאה?)");
        // force=true detaches Android's own driver, so the card is unmounted from the system while we work.
        if (!c.claimInterface(f, true)) {
            c.close();
            throw new IOException("לא ניתן לקבל שליטה בקורא הכרטיסים");
        }
        return new UsbMassStorage(d, c, f, epIn, epOut);
    }

    public UsbDevice getDevice() {
        return device;
    }

    public String name() {
        String m = device.getManufacturerName();
        String p = device.getProductName();
        String s = ((m == null ? "" : m.trim()) + " " + (p == null ? "" : p.trim())).trim();
        return s.isEmpty() ? String.format("USB %04X:%04X", device.getVendorId(), device.getProductId()) : s;
    }

    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            conn.releaseInterface(intf);
        } catch (Exception ignored) {
            // nothing to do
        }
        conn.close();
    }

    public int maxLun() {
        byte[] b = new byte[1];
        int r = conn.controlTransfer(0xA1, 0xFE, 0, intf.getId(), b, 1, 2000);
        if (r != 1) return 0;
        return Math.min(15, b[0] & 0xFF);
    }

    /** Opens every logical unit (multi-slot readers expose one per slot). */
    public List<ScsiDisk> luns() {
        List<ScsiDisk> list = new ArrayList<>();
        int max = maxLun();
        for (int l = 0; l <= max; l++) list.add(new ScsiDisk(this, l));
        return list;
    }

    // ------------------------------------------------------------------ transport

    /** Thrown when the device answers a command with CHECK CONDITION. */
    static class CheckCondition extends IOException {
        CheckCondition() {
            super("check condition");
        }
    }

    /**
     * Runs one SCSI command. data may be null when len == 0.
     * Returns the residue reported by the device.
     */
    synchronized int command(int lun, byte[] cdb, byte[] data, int len, boolean dataIn) throws IOException {
        if (closed) throw new IOException("החיבור לקורא נסגר");
        int t = tag++;
        byte[] cbw = new byte[31];
        put32(cbw, 0, CBW_SIGNATURE);
        put32(cbw, 4, t);
        put32(cbw, 8, len);
        cbw[12] = (byte) (dataIn ? 0x80 : 0x00);
        cbw[13] = (byte) lun;
        cbw[14] = (byte) cdb.length;
        System.arraycopy(cdb, 0, cbw, 15, cdb.length);

        if (conn.bulkTransfer(out, cbw, 31, TIMEOUT) != 31) {
            resetRecovery();
            throw new IOException("שליחת פקודה לקורא נכשלה");
        }

        boolean stalled = false;
        int done = 0;
        while (done < len) {
            int n = Math.min(maxBulk, len - done);
            int r = conn.bulkTransfer(dataIn ? in : out, data, done, n, TIMEOUT);
            if (r < 0) {
                stalled = true;
                clearHalt(dataIn ? in : out);
                break;
            }
            done += r;
            if (dataIn && r < n) break; // short packet ends the data phase
        }

        byte[] csw = new byte[13];
        int r = conn.bulkTransfer(in, csw, 13, TIMEOUT);
        if (r != 13) {
            clearHalt(in);
            r = conn.bulkTransfer(in, csw, 13, TIMEOUT);
        }
        if (r != 13 || get32(csw, 0) != CSW_SIGNATURE || get32(csw, 4) != t) {
            resetRecovery();
            throw new IOException("תשובה לא תקינה מקורא הכרטיסים");
        }
        int status = csw[12] & 0xFF;
        if (status == 1) throw new CheckCondition();
        if (status == 2) {
            resetRecovery();
            throw new IOException("שגיאת פרוטוקול בקורא (phase error)");
        }
        if (stalled && !dataIn) throw new IOException("הכתיבה לכרטיס נעצרה");
        return get32(csw, 8);
    }

    private void clearHalt(UsbEndpoint ep) {
        conn.controlTransfer(0x02, 0x01, 0, ep.getAddress(), null, 0, 2000);
    }

    private void resetRecovery() {
        conn.controlTransfer(0x21, 0xFF, 0, intf.getId(), null, 0, 2000);
        SystemClock.sleep(50);
        clearHalt(in);
        clearHalt(out);
    }

    static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
        b[o + 2] = (byte) (v >>> 16);
        b[o + 3] = (byte) (v >>> 24);
    }

    static int get32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
}
