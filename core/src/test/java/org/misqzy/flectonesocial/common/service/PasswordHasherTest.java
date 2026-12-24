package org.misqzy.flectonesocial.common.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {

    @Test
    void hashesAndVerifiesWithPbkdf2V2() {
        String hash = PasswordHasher.hash("Sup3rS3cret!");
        assertNotNull(hash);
        assertTrue(hash.startsWith("v2:"));
        assertFalse(PasswordHasher.isLegacyHash(hash));
        assertTrue(PasswordHasher.verify("Sup3rS3cret!", hash));
        assertFalse(PasswordHasher.verify("wrong", hash));
        assertFalse(PasswordHasher.verify(null, hash));
    }

    @Test
    void rejectsNullOrBlankStoredHash() {
        assertNull(PasswordHasher.hash(null));
        assertNull(PasswordHasher.hash("   "));
        assertFalse(PasswordHasher.verify("anything", null));
        assertFalse(PasswordHasher.verify("anything", ""));
        assertFalse(PasswordHasher.verify("anything", "   "));
    }

    @Test
    void verifiesLegacySaltedSha256HashesForBackwardsCompatibility() throws Exception {
        byte[] salt = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(salt);
        md.update("legacyPass".getBytes(StandardCharsets.UTF_8));
        String legacy = Base64.getEncoder().encodeToString(salt) + ":"
                + Base64.getEncoder().encodeToString(md.digest());

        assertTrue(PasswordHasher.isLegacyHash(legacy));
        assertTrue(PasswordHasher.verify("legacyPass", legacy));
        assertFalse(PasswordHasher.verify("wrongPass", legacy));
    }
}
