package com.seedguard.config;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;

/** Strongly typed view over config.yml. */
public final class Settings {

    private final SeedGuardPlugin plugin;
    /** True once at least one load() completed successfully. */
    private boolean loadedOnce;

    public boolean generalEnabled;
    public boolean debug;

    public String secretKey;
    public List<String> enabledWorlds;

    public boolean structureSaltsEnabled;
    public boolean logEachSalt;
    public boolean strongholdRings;

    public boolean fakeSeedEnabled;
    public boolean fakeSeedPerPlayer;
    public long fakeSeedRotationTicks;
    public boolean logRotations;
    public long fallbackSeed;

    public boolean firewallEnabled;
    public List<String> blockedCommands;
    public boolean blockExecuteWrappers;
    public List<String> blockedSubstrings;
    public String bypassPermission;
    public String denyMessage;
    public int kickAfterAttempts;
    public int kickWindowSeconds;
    public boolean tabCompleteFilter;

    public boolean locateDecoyEnabled;
    public int decoyRadius;

    public boolean endFingerprintEnabled;
    public boolean endCityGlass;
    public boolean endSpikeHeights;
    public boolean enderEyeJitterEnabled;
    public int enderEyeJitterBlocks;

    public boolean treasureMapEnabled;
    public boolean slimeChunkEnabled;

    public boolean monitorEnabled;
    public int suspicionThreshold;
    public int windowSeconds;
    public String monitorAction;
    public String logFile;
    public boolean logBlockedCommands;

    public boolean seedIntegrityEnabled;
    public int seedIntegrityCheckTicks;

    public boolean guiPlayerFakeSeed;
    public String guiFakeSeedMessage;

    public Settings(SeedGuardPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Load config, generating a secure secret key on first run.
     *
     * Atomic by design: every value is read into a local first and only committed
     * after a fully successful parse. A bad config or I/O error therefore keeps
     * the last known good values instead of leaving half-updated flags behind.
     */
    public void load() {
        try {
            plugin.saveDefaultConfig();
            plugin.reloadConfig();
            FileConfiguration c = plugin.getConfig();

            boolean generalEnabled = c.getBoolean("general.enabled", true);
            boolean debug = c.getBoolean("general.debug", false);

            String secretKey = c.getString("crypto.secret-key", "");
            boolean generateKey = secretKey == null || secretKey.isBlank();
            if (generateKey) {
                secretKey = CryptoUtil.generateSecretKey();
            }
            List<String> enabledWorlds = c.getStringList("crypto.enabled-worlds");
            boolean writeWorlds = enabledWorlds.isEmpty();
            if (writeWorlds) {
                enabledWorlds = List.of("world", "world_nether", "world_the_end");
            }

            boolean structureSaltsEnabled = c.getBoolean("structure-salts.enabled", true);
            boolean logEachSalt = c.getBoolean("structure-salts.log-each-salt", false);
            boolean strongholdRings = c.getBoolean("structure-salts.stronghold-rings", true);

            boolean fakeSeedEnabled = c.getBoolean("fake-seed.enabled", true);
            boolean fakeSeedPerPlayer = c.getBoolean("fake-seed.per-player", true);
            long fakeSeedRotationTicks = boundedLong(c, "fake-seed.rotation-interval-ticks", 1, 1200L);
            boolean logRotations = c.getBoolean("fake-seed.log-rotations", false);
            long fallbackSeed = c.getLong("fake-seed.fallback-seed", 0L);

            boolean firewallEnabled = c.getBoolean("command-firewall.enabled", true);
            List<String> blockedCommands = c.getStringList("command-firewall.blocked-commands");
            boolean writeBlockedCommands = blockedCommands.isEmpty();
            if (writeBlockedCommands) {
                blockedCommands = List.of("seed");
            }
            boolean blockExecuteWrappers = c.getBoolean("command-firewall.block-execute-wrappers", true);
            List<String> blockedSubstrings = c.getStringList("command-firewall.blocked-substrings");
            String bypassPermission = text(c.getString("command-firewall.bypass-permission", "seedguard.bypass"), "seedguard.bypass");
            String denyMessage = text(c.getString("command-firewall.deny-message", "&c该命令已被 SeedGuard 拦截。"),
                    "&c该命令已被 SeedGuard 拦截。");
            int kickAfterAttempts = boundedInt(c, "command-firewall.kick-after-attempts", 0, 0);
            int kickWindowSeconds = boundedInt(c, "command-firewall.kick-window-seconds", 1, 60);
            boolean tabCompleteFilter = c.getBoolean("command-firewall.tab-complete-filter", true);

            // Off by design with structure-salt encryption: salts already relocate
            // structures to seed-decoupled positions, so the real /locate result is
            // both safe and actually points at a findable structure.
            boolean locateDecoyEnabled = c.getBoolean("locate-decoy.enabled", false);
            int decoyRadius = boundedInt(c, "locate-decoy.decoy-radius", 0, 2000);

            boolean endFingerprintEnabled = c.getBoolean("end-fingerprint.enabled", true);
            boolean endCityGlass = c.getBoolean("end-fingerprint.end-city-glass", true);
            boolean endSpikeHeights = c.getBoolean("end-fingerprint.end-spike-heights", true);
            boolean enderEyeJitterEnabled = c.getBoolean("end-fingerprint.ender-eye-jitter", true);
            int enderEyeJitterBlocks = boundedInt(c, "end-fingerprint.ender-eye-jitter-blocks", 0, 3);

            boolean treasureMapEnabled = c.getBoolean("treasure-map.enabled", false);
            boolean slimeChunkEnabled = c.getBoolean("slime-chunk.enabled", false);

            boolean monitorEnabled = c.getBoolean("monitor.enabled", true);
            int suspicionThreshold = boundedInt(c, "monitor.suspicion-threshold", 2, 8);
            int windowSeconds = boundedInt(c, "monitor.window-seconds", 1, 120);
            String monitorAction = text(c.getString("monitor.action", "WARN"), "WARN");
            String logFile = text(c.getString("monitor.log-file", "audit.log"), "audit.log");
            boolean logBlockedCommands = c.getBoolean("monitor.log-blocked-commands", true);

            boolean seedIntegrityEnabled = c.getBoolean("seed-integrity.enabled", true);
            int seedIntegrityCheckTicks = boundedInt(c, "seed-integrity.check-interval-ticks", 1, 200);

            boolean guiPlayerFakeSeed = c.getBoolean("gui.player-fake-seed", true);
            String guiFakeSeedMessage = text(c.getString("gui.fake-seed-message", "&a客户端世界种子: &f%seed%"),
                    "&a客户端世界种子: &f%seed%");

            // ── Commit: all fields change together, on success only. ──
            this.generalEnabled = generalEnabled;
            this.debug = debug;
            this.secretKey = secretKey;
            this.enabledWorlds = enabledWorlds;
            this.structureSaltsEnabled = structureSaltsEnabled;
            this.logEachSalt = logEachSalt;
            this.strongholdRings = strongholdRings;
            this.fakeSeedEnabled = fakeSeedEnabled;
            this.fakeSeedPerPlayer = fakeSeedPerPlayer;
            this.fakeSeedRotationTicks = fakeSeedRotationTicks;
            this.logRotations = logRotations;
            this.fallbackSeed = fallbackSeed;
            this.firewallEnabled = firewallEnabled;
            this.blockedCommands = blockedCommands;
            this.blockExecuteWrappers = blockExecuteWrappers;
            this.blockedSubstrings = blockedSubstrings;
            this.bypassPermission = bypassPermission;
            this.denyMessage = denyMessage;
            this.kickAfterAttempts = kickAfterAttempts;
            this.kickWindowSeconds = kickWindowSeconds;
            this.tabCompleteFilter = tabCompleteFilter;
            this.locateDecoyEnabled = locateDecoyEnabled;
            this.decoyRadius = decoyRadius;
            this.endFingerprintEnabled = endFingerprintEnabled;
            this.endCityGlass = endCityGlass;
            this.endSpikeHeights = endSpikeHeights;
            this.enderEyeJitterEnabled = enderEyeJitterEnabled;
            this.enderEyeJitterBlocks = enderEyeJitterBlocks;
            this.treasureMapEnabled = treasureMapEnabled;
            this.slimeChunkEnabled = slimeChunkEnabled;
            this.monitorEnabled = monitorEnabled;
            this.suspicionThreshold = suspicionThreshold;
            this.windowSeconds = windowSeconds;
            this.monitorAction = monitorAction;
            this.logFile = logFile;
            this.logBlockedCommands = logBlockedCommands;
            this.seedIntegrityEnabled = seedIntegrityEnabled;
            this.seedIntegrityCheckTicks = seedIntegrityCheckTicks;
            this.guiPlayerFakeSeed = guiPlayerFakeSeed;
            this.guiFakeSeedMessage = guiFakeSeedMessage;

            // First-run writes are inside the same guard.
            if (generateKey) {
                c.set("crypto.secret-key", secretKey);
                plugin.saveConfig();
                plugin.getLogger().warning("Generated a new 256-bit secret key. Keep config.yml SECRET and out of git!");
            }
            if (writeWorlds) {
                c.set("crypto.enabled-worlds", enabledWorlds);
                plugin.saveConfig();
            }
            if (writeBlockedCommands) {
                c.set("command-firewall.blocked-commands", blockedCommands);
                plugin.saveConfig();
            }
            loadedOnce = true;
        } catch (Throwable t) {
            String reason = t.getMessage();
            plugin.getLogger().severe("Failed to load configuration (keeping last known good values): "
                    + (reason == null || reason.isBlank() ? t.getClass().getSimpleName() : reason));
            // First run never succeeded: reference fields are still at their null
            // Java defaults. Fill in safe fallbacks so modules cannot NPE.
            // On a reload, keep whatever values the last good load committed.
            if (loadedOnce) return;
            if (secretKey == null || secretKey.isBlank()) secretKey = CryptoUtil.generateSecretKey();
            if (enabledWorlds == null) enabledWorlds = List.of("world", "world_nether", "world_the_end");
            if (blockedCommands == null) blockedCommands = List.of("seed");
            if (blockedSubstrings == null) blockedSubstrings = List.of();
            if (bypassPermission == null) bypassPermission = "seedguard.bypass";
            if (denyMessage == null) denyMessage = "&c该命令已被 SeedGuard 拦截。";
            if (monitorAction == null) monitorAction = "WARN";
            if (logFile == null) logFile = "audit.log";
            if (guiFakeSeedMessage == null) guiFakeSeedMessage = "&a客户端世界种子: &f%seed%";
        }
    }

    private static String text(String value, String fallback) {
        return value == null ? fallback : value;
    }

    /** Values below {@code min} are invalid: warn and fall back to {@code fallback}. */
    private int boundedInt(FileConfiguration c, String path, int min, int fallback) {
        int value = c.getInt(path, fallback);
        if (value < min) {
            plugin.getLogger().warning("Config '" + path + "' = " + value + " is below minimum " + min
                    + "; using default " + fallback + ".");
            return fallback;
        }
        return value;
    }

    /** Long variant of {@link #boundedInt(FileConfiguration, String, int, int)}. */
    private long boundedLong(FileConfiguration c, String path, long min, long fallback) {
        long value = c.getLong(path, fallback);
        if (value < min) {
            plugin.getLogger().warning("Config '" + path + "' = " + value + " is below minimum " + min
                    + "; using default " + fallback + ".");
            return fallback;
        }
        return value;
    }
}
