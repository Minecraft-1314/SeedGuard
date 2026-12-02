package com.seedguard.crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CryptoUtilTest {

    @Test
    void derivationIsDeterministic() {
        int a = CryptoUtil.deriveIntSalt("secret", 12345L, "minecraft:villages");
        int b = CryptoUtil.deriveIntSalt("secret", 12345L, "minecraft:villages");
        assertEquals(a, b);
    }

    @Test
    void differentInputsGiveDifferentSalts() {
        int a = CryptoUtil.deriveIntSalt("secret", 12345L, "minecraft:villages");
        int b = CryptoUtil.deriveIntSalt("secret", 12345L, "minecraft:strongholds");
        int c = CryptoUtil.deriveIntSalt("other", 12345L, "minecraft:villages");
        assertNotEquals(a, b);
        assertNotEquals(a, c);
    }

    @Test
    void derivedNonZeroLongIsNeverZero() {
        for (int i = 0; i < 100; i++) {
            long v = CryptoUtil.deriveNonZeroLong("secret", i, "fake_seed:" + i);
            assertNotEquals(0L, v);
        }
    }

    @Test
    void generatedKeysAre64HexChars() {
        String key = CryptoUtil.generateSecretKey();
        assertEquals(64, key.length());
        assertTrue(key.matches("[0-9a-f]{64}"));
    }
}
