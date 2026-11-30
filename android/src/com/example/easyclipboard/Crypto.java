package com.example.easyclipboard;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Mismo formato que EasyClipboard para Windows (sync.cs): "ECS1" · IV(16) · AES-256-CBC(gzip(json)) · HMAC-SHA256(32). */
final class Crypto {
    private static final byte[] MAGIC = {'E', 'C', 'S', '1'};
    private static final int IV = 16, MAC = 32;

    static byte[] parseKey(String text) throws SyncException {
        byte[] k;
        try { k = Base64.getMimeDecoder().decode(text == null ? "" : text.trim()); }
        catch (IllegalArgumentException e) { throw new SyncException("La clave no es Base64 válido."); }
        if (k.length != 64) throw new SyncException("La clave debe ser de 64 bytes (88 caracteres en Base64).");
        return k;
    }

    static String fingerprint(byte[] key) {
        return Base64.getEncoder().encodeToString(sha256(key)).substring(0, 12);
    }

    static byte[] sha256(byte[] data) {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String hash(String text) {
        return Base64.getEncoder().encodeToString(sha256(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[][] split(byte[] key) throws Exception {
        Mac h = Mac.getInstance("HmacSHA256");
        h.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] enc = h.doFinal("EasyClipboard/enc/v1".getBytes(StandardCharsets.US_ASCII));
        byte[] mac = h.doFinal("EasyClipboard/mac/v1".getBytes(StandardCharsets.US_ASCII));
        return new byte[][] {enc, mac};
    }

    static byte[] encrypt(byte[] key, byte[] plain) throws SyncException {
        try {
            byte[][] k = split(key);
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(packed)) { gz.write(plain); }
            byte[] iv = new byte[IV];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k[0], "AES"), new IvParameterSpec(iv));
            byte[] ct = c.doFinal(packed.toByteArray());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(MAGIC); out.write(iv); out.write(ct);
            byte[] head = out.toByteArray();
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(k[1], "HmacSHA256"));
            out.write(m.doFinal(head));
            return out.toByteArray();
        } catch (Exception e) { throw new SyncException("No se pudo cifrar: " + e.getMessage()); }
    }

    static byte[] decrypt(byte[] key, byte[] blob) throws SyncException {
        if (blob == null || blob.length < MAGIC.length + IV + 16 + MAC) throw new SyncException("El blob remoto está incompleto.");
        for (int i = 0; i < MAGIC.length; i++) if (blob[i] != MAGIC[i]) throw new SyncException("El blob remoto no tiene un formato reconocido.");
        try {
            byte[][] k = split(key);
            int headLen = blob.length - MAC;
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(k[1], "HmacSHA256"));
            m.update(blob, 0, headLen);
            if (!MessageDigest.isEqual(m.doFinal(), Arrays.copyOfRange(blob, headLen, blob.length)))
                throw new SyncException("La clave de cifrado no coincide con la de tus otros equipos.");
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k[0], "AES"), new IvParameterSpec(blob, MAGIC.length, IV));
            byte[] packed = c.doFinal(blob, MAGIC.length + IV, headLen - MAGIC.length - IV);
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(packed))) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = gz.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } catch (SyncException e) { throw e; }
        catch (Exception e) { throw new SyncException("No se pudo descifrar: " + e.getMessage()); }
    }
}
