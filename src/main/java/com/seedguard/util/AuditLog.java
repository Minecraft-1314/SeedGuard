package com.seedguard.util;

import com.seedguard.SeedGuardPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.locks.ReentrantLock;

/** Append-only audit log used by the firewall and behaviour monitor. */
public final class AuditLog {

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final SeedGuardPlugin plugin;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Path file;
    private volatile boolean enabled = true;
    private volatile boolean warned;

    public AuditLog(SeedGuardPlugin plugin) {
        this.plugin = plugin;
    }

    public void init(String fileName) {
        // Path traversal / absolute path guard: the resolved file must stay
        // strictly inside the plugin's own data folder.
        String name = fileName == null || fileName.isBlank() ? "audit.log" : fileName;
        Path base;
        try {
            base = plugin.getDataFolder().toPath().normalize().toAbsolutePath();
        } catch (Throwable t) {
            disable();
            logWarning("Could not resolve audit data folder: " + t.getClass().getSimpleName());
            return;
        }
        Path target;
        try {
            Path raw = Path.of(name);
            if (raw.isAbsolute()) {
                throw new IllegalArgumentException("absolute paths are not allowed");
            }
            target = base.resolve(name).normalize().toAbsolutePath();
            if (!target.startsWith(base) || target.equals(base)) {
                throw new IllegalArgumentException("path escapes the data folder");
            }
        } catch (Throwable t) {
            logWarning("Rejected unsafe audit log path '" + name + "'; falling back to audit.log: "
                    + t.getMessage());
            name = "audit.log";
            target = base.resolve(name).normalize().toAbsolutePath();
        }

        try {
            Files.createDirectories(base);
            if (!Files.exists(target)) {
                Files.writeString(target, "# SeedGuard-Folia audit log\n", StandardCharsets.UTF_8);
            }
            file = target;
            enabled = true;
        } catch (Throwable t) {
            // Fail closed: never spam warnings from every subsequent write.
            disable();
            logWarning("Could not initialise audit log: " + t.getMessage());
        }
    }

    private void disable() {
        enabled = false;
        file = null;
    }

    /** Log a warning once; repeated init/write failures stay silent. */
    private void logWarning(String message) {
        if (warned) return;
        warned = true;
        plugin.getLogger().warning(message);
    }

    /** Asynchronous, fire-and-forget append. Never blocks the calling thread. */
    public void write(String category, String message) {
        if (!enabled) return;
        Path current = file;
        if (current == null) return;
        String line = "[" + TS.format(Instant.now()) + "] [" + category + "] " + message + "\n";
        try {
            plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
                if (!enabled) return;
                // Serialise appends so concurrent async scheduler threads cannot interleave writes.
                lock.lock();
                try {
                    if (!enabled) return;
                    Files.writeString(current, line, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (IOException e) {
                    disable();
                    logWarning("Could not write audit log: " + e.getMessage());
                } finally {
                    lock.unlock();
                }
            });
        } catch (Throwable t) {
            disable();
            logWarning("Could not schedule audit log write: " + t.getMessage());
        }
    }
}
