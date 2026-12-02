package com.seedguard.monitor;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.config.Settings;
import com.seedguard.util.AuditLog;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Tracks per-player "suspicion" events (blocked commands, structure locates)
 * within a rolling window and applies a configurable action when a threshold
 * is exceeded.
 */
public final class BehaviourMonitor {

    private final SeedGuardPlugin plugin;
    private final AuditLog audit;
    private final Map<UUID, Deque<Long>> events = new ConcurrentHashMap<>();

    public BehaviourMonitor(SeedGuardPlugin plugin, AuditLog audit) {
        this.plugin = plugin;
        this.audit = audit;
    }

    /** Record one suspicious action for a player. */
    public void recordSuspicion(UUID uuid) {
        Settings settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.monitorEnabled) return;

        long now = System.currentTimeMillis();
        // LinkedBlockingDeque gives thread-safe head/tail ops; the synchronized
        // block below additionally makes the poll/add/threshold sequence atomic.
        Deque<Long> times = events.computeIfAbsent(uuid, k -> new LinkedBlockingDeque<>());
        long cutoff = now - settings.windowSeconds * 1000L;
        boolean triggered;
        synchronized (times) {
            while (!times.isEmpty() && times.peekFirst() < cutoff) times.pollFirst();
            times.addLast(now);
            triggered = times.size() >= settings.suspicionThreshold;
            if (triggered) {
                times.clear();
            }
        }
        if (triggered) {
            applyAction(uuid, settings);
        }
    }

    private void applyAction(UUID uuid, Settings settings) {
        String action = settings.monitorAction.toUpperCase(Locale.ROOT);
        Player player = Bukkit.getPlayer(uuid);
        String name = player != null ? player.getName() : uuid.toString();
        if (audit != null) {
            audit.write("MONITOR", "Suspicion threshold reached for " + name + " (" + uuid + "): action=" + action);
        }

        // Folia: kick/message/ban must run on the entity's own region thread.
        // Fall back to the global region thread when the player is offline,
        // so LOG/WARN actions and BanList access still happen reliably.
        Runnable body = () -> {
            try {
                switch (action) {
                    case "KICK" -> {
                        if (player != null) player.kickPlayer(plugin.color("&c检测到可疑的种子破解行为。"));
                    }
                    case "BAN" -> {
                        if (player != null) {
                            // BanList is generally safe to access from the entity thread;
                            // keep a guard so an API change cannot crash the monitor.
                            try {
                                Bukkit.getBanList(org.bukkit.BanList.Type.NAME).addBan(
                                        player.getName(), "Seed cracking behaviour detected", null, "SeedGuard");
                            } catch (Throwable t) {
                                plugin.getLogger().severe("[MONITOR] Ban failed for " + name + ": "
                                        + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
                            }
                            player.kickPlayer(plugin.color("&c检测到可疑的种子破解行为，已被封禁。"));
                        }
                    }
                    case "WARN" -> {
                        if (player != null) player.sendMessage(plugin.color("&e警告：检测到可疑的种子探测行为。"));
                    }
                    case "LOG" -> {
                        plugin.getLogger().warning("[MONITOR] Suspicious seed cracking activity from " + name);
                    }
                    default -> {
                        plugin.getLogger().warning("[MONITOR] Suspicious activity from " + name + " (action=" + action + ")");
                    }
                }
            } catch (Throwable t) {
                plugin.getLogger().severe("[MONITOR] Action " + action + " failed for " + name + ": "
                        + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()));
            }
        };

        try {
            if (player != null) {
                player.getScheduler().run(plugin, task -> {}, body);
            } else {
                Bukkit.getGlobalRegionScheduler().run(plugin, task -> body.run());
            }
        } catch (Throwable t) {
            // Last-resort inline execution so a scheduler failure still logs.
            try {
                body.run();
            } catch (Throwable ignored) {
            }
        }
    }

    public void forget(UUID uuid) {
        events.remove(uuid);
    }
}
