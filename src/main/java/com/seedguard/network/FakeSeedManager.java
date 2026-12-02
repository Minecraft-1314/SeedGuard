package com.seedguard.network;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the fake hashedSeed each client receives in JOIN_GAME / RESPAWN.
 *
 * Every player gets a different seed, derived from the secret key + player UUID
 * so that two clients cannot correlate their observations. Seeds are rotated
 * on a configurable interval to defeat long-term statistical cross-referencing.
 *
 * In non-per-player mode a single, deterministic non-zero fake seed is derived
 * from the world seed and cached once at construction: getSeed() never touches
 * the Bukkit world API (which is illegal from Netty threads) and never returns
 * the real seed.
 */
public final class FakeSeedManager {

    private final SeedGuardPlugin plugin;
    private final String secret;
    private final long worldSeed;
    private final boolean perPlayer;
    /** Effective shared fake seed used when per-player mode is disabled. */
    private final long effectiveFallbackSeed;

    private final Map<UUID, Long> playerSeeds = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRotation = new ConcurrentHashMap<>();

    public FakeSeedManager(SeedGuardPlugin plugin, String secret, long worldSeed,
                           boolean perPlayer, long fallbackSeed) {
        this.plugin = plugin;
        this.secret = secret;
        this.worldSeed = worldSeed;
        this.perPlayer = perPlayer;
        // 显式配置的非零 fallback 优先；否则从已有世界种子派生一个非零假种子并缓存，
        // 避免在 Netty 线程调用 getServerSeed()（遍历世界）以及误把真实种子当假种子返回。
        this.effectiveFallbackSeed = fallbackSeed != 0L
                ? fallbackSeed
                : CryptoUtil.deriveNonZeroLong(secret, worldSeed, "fake_seed:shared");
    }

    /** Seed for the given player; generated and cached on first request. */
    public long getSeed(UUID uuid) {
        if (!perPlayer) {
            return effectiveFallbackSeed;
        }
        return playerSeeds.computeIfAbsent(uuid,
                id -> CryptoUtil.deriveNonZeroLong(secret, worldSeed, "fake_seed:" + id));
    }

    /** Replace a player's fake seed with a fresh unrelated value. */
    public long rotate(UUID uuid) {
        if (!perPlayer) {
            // 共享假种子模式：轮换没有实际意义，直接返回缓存的共享假种子，
            // 不写 playerSeeds / lastRotation，避免无意义的状态污染。
            return effectiveFallbackSeed;
        }
        long fresh = CryptoUtil.randomSeed();
        playerSeeds.put(uuid, fresh);
        lastRotation.put(uuid, System.currentTimeMillis());
        return fresh;
    }

    public void forget(UUID uuid) {
        playerSeeds.remove(uuid);
        lastRotation.remove(uuid);
    }

    public long getLastRotation(UUID uuid) {
        return lastRotation.getOrDefault(uuid, 0L);
    }

    public boolean isPerPlayer() {
        return perPlayer;
    }
}
