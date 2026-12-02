package com.seedguard.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Pure SHA-256 derivation helpers. Kept free of Bukkit/NMS imports so it can be
 * unit-tested on the JVM without a server.
 *
 * Every derivation is keyed by a secret 256-bit value stored in config.yml, so
 * knowing the world seed alone is not enough to reproduce the derived values.
 */
public final class CryptoUtil {

    private static final SecureRandom RNG = new SecureRandom();

    private CryptoUtil() {}

    /** Generate a new 256-bit key, hex encoded (64 characters). */
    public static String generateSecretKey() {
        byte[] key = new byte[32];
        RNG.nextBytes(key);
        return HexFormat.of().formatHex(key);
    }

    /** A cryptographically strong random 64-bit seed (non-zero). */
    public static long randomSeed() {
        long seed;
        do {
            seed = RNG.nextLong();
        } while (seed == 0L);
        return seed;
    }

    /** Derive a random int in [origin, origin + bound) without modulo bias. */
    public static int randomInt(int origin, int bound) {
        return RNG.nextInt(origin, bound);
    }

    /**
     * SHA-256(secret + ":" + worldSeed + ":" + purpose) -> first 4 bytes -> int.
     * Used for each StructureSet's placement salt.
     */
    public static int deriveIntSalt(String secret, long worldSeed, String purpose) {
        return ByteBuffer.wrap(hash(secret, worldSeed, purpose), 0, 4).getInt();
    }

    /**
     * SHA-256(secret + ":" + worldSeed + ":" + purpose) -> first 8 bytes -> long.
     * Used for the stronghold concentric-ring seed and fake client seeds.
     */
    public static long deriveLong(String secret, long worldSeed, String purpose) {
        return ByteBuffer.wrap(hash(secret, worldSeed, purpose), 0, 8).getLong();
    }

    /**
     * Derive a non-zero long. If the 8-byte prefix happens to be 0, falls back
     * to the next 8 bytes of the same digest (deterministic).
     */
    public static long deriveNonZeroLong(String secret, long worldSeed, String purpose) {
        byte[] digest = hash(secret, worldSeed, purpose);
        long value = ByteBuffer.wrap(digest, 0, 8).getLong();
        if (value == 0L) {
            value = ByteBuffer.wrap(digest, 8, 8).getLong();
        }
        return value == 0L ? 0x5DEECE66DL : value;
    }

    private static byte[] hash(String secret, long worldSeed, String purpose) {
        String input = secret + ":" + worldSeed + ":" + purpose;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable in this JVM", e);
        }
    }
}
