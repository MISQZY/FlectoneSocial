package org.misqzy.flectonesocial.common.service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Password hashing for private custom channels using salted PBKDF2-HMAC-SHA256
 * with constant-time verification and backwards-compatible verification for legacy
 * salted SHA-256 hashes ({@code salt:digest}).
 */
public final class PasswordHasher {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SALT_BYTES = 16;
    private static final int PBKDF2_ITERATIONS = 100_000;
    private static final int PBKDF2_KEY_BITS = 256;
    private static final String V2_PREFIX = "v2:";
    private static final String PBKDF2_ALGO = "PBKDF2WithHmacSHA256";

    private PasswordHasher() {}

    public static String hash(String plainPassword) {
        if (plainPassword == null || plainPassword.isBlank()) return null;
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(plainPassword, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
        return V2_PREFIX + PBKDF2_ITERATIONS + ":"
                + Base64.getEncoder().encodeToString(salt) + ":"
                + Base64.getEncoder().encodeToString(derived);
    }

    public static boolean verify(String plainPassword, String storedHash) {
        if (plainPassword == null || storedHash == null || storedHash.isBlank()) return false;
        if (storedHash.startsWith(V2_PREFIX)) {
            return verifyV2(plainPassword, storedHash);
        }
        return verifyLegacySha256(plainPassword, storedHash);
    }

    public static boolean isLegacyHash(String storedHash) {
        return storedHash != null && !storedHash.isBlank() && !storedHash.startsWith(V2_PREFIX);
    }

    private static boolean verifyV2(String plainPassword, String storedHash) {
        String[] parts = storedHash.split(":");
        if (parts.length != 4) return false;
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < 1_000 || iterations > 2_000_000) return false;
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            if (salt.length == 0 || expected.length == 0) return false;
            byte[] actual = pbkdf2(plainPassword, salt, iterations, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean verifyLegacySha256(String plainPassword, String storedHash) {
        int sep = storedHash.indexOf(':');
        if (sep <= 0 || sep >= storedHash.length() - 1) return false;
        try {
            byte[] salt = Base64.getDecoder().decode(storedHash.substring(0, sep));
            byte[] expected = Base64.getDecoder().decode(storedHash.substring(sep + 1));
            byte[] actual = sha256(salt, plainPassword);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, keyBits);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance(PBKDF2_ALGO);
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(PBKDF2_ALGO + " unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] sha256(byte[] salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(password.getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
