// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import javax.crypto.Cipher;

/** This phone's ADB identity: a 2048-bit RSA key stored in app-private storage. */
final class AdbKey {
    // DER prefix for a SHA-1 DigestInfo. adbd treats the 20-byte token as the digest.
    private static final byte[] SHA1_PREFIX = {
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };
    private static final int WORDS = 64; // 2048 bits / 32

    private final PrivateKey privateKey;
    final RSAPublicKey publicKey;

    private AdbKey(PrivateKey privateKey, RSAPublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    static synchronized AdbKey loadOrCreate(File dir) throws GeneralSecurityException, IOException {
        File priv = new File(dir, "adbkey.pk8"), pub = new File(dir, "adbkey.x509");
        KeyFactory rsa = KeyFactory.getInstance("RSA");
        if (priv.isFile() && pub.isFile()) {
            try {
                return new AdbKey(
                    rsa.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(priv.toPath()))),
                    (RSAPublicKey) rsa.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(pub.toPath()))));
            } catch (GeneralSecurityException | IOException | ClassCastException e) {
                // Unreadable key: fall through and create a new one.
            }
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        Files.write(priv.toPath(), pair.getPrivate().getEncoded());
        Files.write(pub.toPath(), pair.getPublic().getEncoded());
        return new AdbKey(pair.getPrivate(), (RSAPublicKey) pair.getPublic());
    }

    PrivateKey privateKey() { return privateKey; }

    /** Signs an ADB AUTH token (PKCS#1 v1.5, SHA-1 DigestInfo over the raw token). */
    byte[] sign(byte[] token) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        cipher.update(SHA1_PREFIX);
        return cipher.doFinal(token);
    }

    /** Public key in Android's adb format: base64(RSAPublicKey struct) + " name\0". */
    byte[] publicKeyPayload(String name) {
        BigInteger n = publicKey.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(32 * WORDS * 2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 4 * WORDS * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(WORDS).putInt(n0inv.intValue());
        putWords(b, n);
        putWords(b, rr);
        b.putInt(publicKey.getPublicExponent().intValue());
        String text = Base64.getEncoder().encodeToString(b.array()) + " " + name + "\0";
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static void putWords(ByteBuffer b, BigInteger value) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < WORDS; i++) b.putInt(value.shiftRight(32 * i).and(mask).intValue());
    }
}
