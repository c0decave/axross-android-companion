package io.github.c0decave.axross.mirror;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.FileDescriptor;
import java.util.HashMap;
import java.util.Map;

/**
 * The session's HID devices through the kernel's UHID (/dev/uhid, which the
 * shell may open on the Android versions where adbd gives it the uhid
 * group and SELinux lets it - probed at the start, HELLO's CAP_UHID). One
 * file descriptor per device; closing it removes the device, so the end of
 * the helper removes every device it made. Nothing typed is logged.
 */
final class Uhid {
    static final String PATH = "/dev/uhid";
    /** At most this many devices at once. */
    static final int MAX_DEVICES = 4;

    private static final class Device {
        final FileDescriptor fd;
        final int kind;

        Device(FileDescriptor fd, int kind) {
            this.fd = fd;
            this.kind = kind;
        }
    }

    private final Map<Integer, Device> devices = new HashMap<>();
    /** The input port ("phys") of the session's devices, or null. */
    private final String phys;

    Uhid(String phys) {
        this.phys = phys;
    }

    /** Whether /dev/uhid can be opened for writing (a probe: closed again at once). */
    static boolean available() {
        try {
            FileDescriptor fd = Os.open(PATH, OsConstants.O_RDWR, 0);
            Os.close(fd);
            return true;
        } catch (ErrnoException | RuntimeException e) {
            return false;
        }
    }

    /** Opens device {@code id} of {@code kind}; null when it worked, else why not (no content). */
    synchronized String open(int id, int kind) {
        if (devices.containsKey(id)) {
            return "uhid: the id is open";
        }
        if (devices.size() >= MAX_DEVICES) {
            return "uhid: too many devices";
        }
        FileDescriptor fd;
        try {
            fd = Os.open(PATH, OsConstants.O_RDWR, 0);
        } catch (ErrnoException e) {
            return "uhid: not allowed on this phone (" + OsConstants.errnoName(e.errno) + ")";
        }
        try {
            byte[] req = Hid.create2(kind, phys);
            Os.write(fd, req, 0, req.length);
        } catch (ErrnoException | java.io.InterruptedIOException e) {
            close(fd);
            return "uhid: the device was refused";
        }
        devices.put(id, new Device(fd, kind));
        return null;
    }

    /** A report to device {@code id}; null when it went, else why not. */
    synchronized String input(int id, byte[] report) {
        Device d = devices.get(id);
        if (d == null) {
            return "uhid: no such device";
        }
        if (report.length != Hid.reportSize(d.kind)) {
            return "uhid: a report of the wrong size";
        }
        try {
            byte[] req = Hid.input2(report);
            Os.write(d.fd, req, 0, req.length);
            return null;
        } catch (ErrnoException | java.io.InterruptedIOException e) {
            devices.remove(id);
            close(d.fd);
            return "uhid: the device is gone";
        }
    }

    /** Device {@code id}'s neutral report (a late HID_INPUT: nothing pressed); null when it went, else why not. */
    synchronized String neutral(int id) {
        Device d = devices.get(id);
        if (d == null) {
            return "uhid: no such device";
        }
        return input(id, Hid.neutral(d.kind));
    }

    /** Closes device {@code id}; whether it was open. */
    synchronized boolean close(int id) {
        Device d = devices.remove(id);
        if (d == null) {
            return false;
        }
        destroy(d.fd);
        return true;
    }

    /** Every device closed (the session's end). */
    synchronized void closeAll() {
        for (Device d : devices.values()) {
            destroy(d.fd);
        }
        devices.clear();
    }

    synchronized boolean has(int id) {
        return devices.containsKey(id);
    }

    synchronized boolean isEmpty() {
        return devices.isEmpty();
    }

    private static void destroy(FileDescriptor fd) {
        try {
            byte[] req = Hid.destroy();
            Os.write(fd, req, 0, req.length);
        } catch (ErrnoException | java.io.InterruptedIOException | RuntimeException e) {
            // (closing removes it too)
        }
        close(fd);
    }

    private static void close(FileDescriptor fd) {
        try {
            Os.close(fd);
        } catch (ErrnoException | RuntimeException e) {
            // (gone)
        }
    }
}
