// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import android.os.Build;
import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Date;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.conscrypt.Conscrypt;

/**
 * Wireless ADB client for installing the watch app (pairing + TLS via libadb-android).
 * Uses the same RSA key as the goggles connection, wrapped in a self-signed certificate.
 */
final class WatchAdb extends AbsAdbConnectionManager {
    private final PrivateKey privateKey;
    private final Certificate certificate;

    static {
        // Wireless debugging pairing needs TLS 1.3 keying-material export, which Conscrypt provides.
        if (Security.getProvider("Conscrypt") == null) Security.insertProviderAt(Conscrypt.newProvider(), 1);
    }

    WatchAdb(File dir, AdbKey key) throws Exception {
        setApi(Build.VERSION.SDK_INT);
        privateKey = key.privateKey();
        certificate = loadOrCreateCertificate(new File(dir, "adbkey.crt"), key);
    }

    @Override protected PrivateKey getPrivateKey() { return privateKey; }

    @Override protected Certificate getCertificate() { return certificate; }

    @Override protected String getDeviceName() { return "n3keypad@" + Build.MODEL; }

    /** Streams an APK to the package manager and returns its output ("Success" on success). */
    String install(byte[] apk) throws Exception {
        AdbStream stream = openStream("exec:cmd package install -r -S " + apk.length);
        try {
            OutputStream out = stream.openOutputStream();
            out.write(apk);
            out.flush();
            return readAll(stream);
        } finally {
            try { stream.close(); } catch (Exception ignored) { }
        }
    }

    /** Runs a shell command on the watch and returns its output. */
    String shell(String command) throws Exception {
        AdbStream stream = openStream("shell:" + command);
        try {
            return readAll(stream);
        } finally {
            try { stream.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * Reads until the watch closes the stream. libadb signals the end by throwing
     * "Stream closed." instead of returning -1, so that counts as a normal end.
     */
    private static String readAll(AdbStream stream) throws Exception {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        InputStream in = stream.openInputStream();
        byte[] buffer = new byte[1024];
        try {
            for (int n; (n = in.read(buffer)) != -1; ) result.write(buffer, 0, n);
        } catch (java.io.IOException e) {
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (!m.contains("closed")) throw e;
        }
        return result.toString("UTF-8").trim();
    }

    private static synchronized Certificate loadOrCreateCertificate(File file, AdbKey key) throws Exception {
        CertificateFactory x509 = CertificateFactory.getInstance("X.509");
        if (file.isFile()) {
            try (InputStream in = new FileInputStream(file)) {
                Certificate saved = x509.generateCertificate(in);
                if (saved.getPublicKey().equals(key.publicKey)) return saved;
            } catch (Exception ignored) {
                // Recreate below.
            }
        }
        long now = System.currentTimeMillis(), day = 86_400_000L;
        X500Name name = new X500Name("CN=n3keypad");
        byte[] der = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now),
                new Date(now - day), new Date(now + 3650 * day), name, key.publicKey)
            .build(new JcaContentSignerBuilder("SHA256withRSA").build(key.privateKey()))
            .getEncoded();
        Files.write(file.toPath(), der);
        return x509.generateCertificate(new ByteArrayInputStream(der));
    }
}
