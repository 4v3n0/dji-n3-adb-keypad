// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/** Minimal ADB host over Android's USB host API: connect, authenticate, run shell commands. */
final class AdbUsb implements Closeable {
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f,
        OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final int VERSION = 0x01000000, MAX_DATA = 4096, TIMEOUT_MS = 10_000;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_PUBLIC_KEY = 3;

    private final UsbDeviceConnection connection;
    private final UsbInterface adbInterface;
    private final UsbEndpoint in, out;
    private int nextStreamId = 1;

    private static final class Packet {
        int command, arg0, arg1;
        byte[] data;
    }

    /** The ADB interface is vendor class 0xFF, subclass 0x42, protocol 0x01. */
    static UsbInterface findInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface f = device.getInterface(i);
            if (f.getInterfaceClass() == 0xff && f.getInterfaceSubclass() == 0x42
                    && f.getInterfaceProtocol() == 0x01 && f.getEndpointCount() == 2) return f;
        }
        return null;
    }

    static AdbUsb open(UsbManager manager, UsbDevice device, AdbKey key, String name)
            throws IOException, GeneralSecurityException {
        UsbInterface f = findInterface(device);
        if (f == null) throw new IOException("This USB device has no ADB interface.");
        UsbDeviceConnection c = manager.openDevice(device);
        if (c == null) throw new IOException("Could not open the USB device.");
        if (!c.claimInterface(f, true)) {
            c.close();
            throw new IOException("Could not claim ADB. Close Termux or other ADB apps and try again.");
        }
        AdbUsb session = null;
        try {
            session = new AdbUsb(c, f);
            session.handshake(key, name);
            return session;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            if (session != null) session.close();
            else { c.releaseInterface(f); c.close(); }
            throw e;
        }
    }

    private AdbUsb(UsbDeviceConnection connection, UsbInterface adbInterface) throws IOException {
        this.connection = connection;
        this.adbInterface = adbInterface;
        UsbEndpoint a = adbInterface.getEndpoint(0), b = adbInterface.getEndpoint(1);
        if (a.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK || b.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK)
            throw new IOException("Unexpected USB endpoint layout.");
        in = a.getDirection() == UsbConstants.USB_DIR_IN ? a : b;
        out = in == a ? b : a;
    }

    private void handshake(AdbKey key, String name) throws IOException, GeneralSecurityException {
        send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.US_ASCII));
        boolean signed = false, offeredKey = false;
        while (true) {
            Packet p = offeredKey
                ? read(30_000, "The goggles did not accept this phone's ADB key.")
                : read(5_000, "No ADB response from the goggles.");
            if (p.command == CNXN) return;
            if (p.command != AUTH || p.arg0 != AUTH_TOKEN) continue;
            if (!signed) {
                send(AUTH, AUTH_SIGNATURE, 0, key.sign(p.data));
                signed = true;
            } else if (!offeredKey) {
                send(AUTH, AUTH_PUBLIC_KEY, 0, key.publicKeyPayload(name));
                offeredKey = true;
            } else {
                throw new IOException("ADB authorization was rejected.");
            }
        }
    }

    /** Runs one shell command and returns its output. */
    String shell(String command) throws IOException {
        int local = nextStreamId++, remote = 0;
        send(OPEN, local, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L;
        while (true) {
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            if (left <= 0) throw new IOException("The goggles stopped responding.");
            Packet p = read((int) left, "The goggles stopped responding.");
            if (p.arg1 != local) continue; // leftovers from an earlier stream
            if (p.command == OKAY) {
                remote = p.arg0;
            } else if (p.command == WRTE) {
                output.write(p.data, 0, p.data.length);
                send(OKAY, local, p.arg0, null);
            } else if (p.command == CLSE) {
                if (remote != 0) send(CLSE, local, remote, null);
                return output.toString("UTF-8");
            }
        }
    }

    private void send(int command, int arg0, int arg1, byte[] data) throws IOException {
        int length = data == null ? 0 : data.length, checksum = 0;
        for (int i = 0; i < length; i++) checksum += data[i] & 0xff;
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command).putInt(arg0).putInt(arg1).putInt(length).putInt(checksum).putInt(~command);
        write(header.array());
        if (length > 0) write(data);
    }

    private void write(byte[] bytes) throws IOException {
        for (int off = 0; off < bytes.length; ) {
            int n = connection.bulkTransfer(out, bytes, off, bytes.length - off, TIMEOUT_MS);
            if (n <= 0) throw new IOException("USB write failed.");
            off += n;
        }
    }

    private Packet read(int timeoutMs, String timeoutMessage) throws IOException {
        byte[] header = new byte[24];
        if (connection.bulkTransfer(in, header, 24, timeoutMs) != 24) throw new IOException(timeoutMessage);
        ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        Packet p = new Packet();
        p.command = b.getInt();
        p.arg0 = b.getInt();
        p.arg1 = b.getInt();
        int length = b.getInt();
        b.getInt(); // checksum
        if (b.getInt() != ~p.command || length < 0 || length > (1 << 20)) throw new IOException("Corrupt ADB packet.");
        p.data = new byte[length];
        for (int got = 0; got < length; ) {
            int n = connection.bulkTransfer(in, p.data, got, length - got, timeoutMs);
            if (n <= 0) throw new IOException(timeoutMessage);
            got += n;
        }
        return p;
    }

    @Override public void close() {
        try { connection.releaseInterface(adbInterface); } catch (RuntimeException ignored) { }
        connection.close();
    }
}
