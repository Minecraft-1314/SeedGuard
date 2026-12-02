package com.seedguard.world;

import com.seedguard.SeedGuardPlugin;
import org.bukkit.World;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Periodically verifies that each protected world's internal (NMS) level seed
 * still matches the seed captured at startup. External tools that rewrite the
 * level seed at runtime (to read structures for a given seed) are detected here.
 *
 * Duck-typed reflection: we locate a non-static, non-final {@code long} field
 * whose NAME matches a strict whitelist ("seed" but not "level"/"time"/"salt").
 * We never guess a field by value - ambiguous matches cause the pin to be
 * rejected. Reads and rollbacks are dispatched to the owning world's region
 * thread via {@code plugin.getServer().getRegionScheduler().execute(plugin, world, 0, 0, ...)}
 * (Folia 26.3 exposes the region scheduler on Server, not on World).
 */
public final class SeedIntegrityWatchdog {

    private final SeedGuardPlugin plugin;
    private final Map<String, Pinned> pins = new ConcurrentHashMap<>();

    public SeedIntegrityWatchdog(SeedGuardPlugin plugin) {
        this.plugin = plugin;
    }

    /** Capture the internal seed field for a world; returns true if pinned. */
    public boolean pin(World world) {
        if (!plugin.getSettings().seedIntegrityEnabled) return false;
        try {
            long apiSeed = world.getSeed();
            Object nmsLevel = world.getClass().getMethod("getHandle").invoke(world);
            Field f = findSeedField(nmsLevel.getClass());
            if (f == null) {
                plugin.getLogger().warning("[WATCHDOG] Could not pin seed field for world '"
                        + world.getName() + "' - integrity check unavailable.");
                return false;
            }
            f.setAccessible(true);
            // Pinned 持有 World 引用，checkAll 才能投递到正确的区域线程
            pins.put(world.getName(), new Pinned(world, f, nmsLevel, apiSeed));
            if (plugin.getSettings().debug) {
                plugin.getLogger().info("[WATCHDOG] pinned " + world.getName() + " seed=" + apiSeed);
            }
            return true;
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "[WATCHDOG] pin failed for " + world.getName(), t);
            return false;
        }
    }

    /** Re-read every pinned world and report/restore drift. */
    public void checkAll() {
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.seedIntegrityEnabled) return;
        try {
            for (Pinned p : pins.values()) {
                // 读取/回滚必须在该世界所属区域线程执行。
                // Folia 26.3 API 中 getRegionScheduler() 只在 Server 上，World 没有；
                // 用 (world, 0, 0) 把任务投递到该世界 0,0 区域线程（NMS level 对象是同一实例）。
                plugin.getServer().getRegionScheduler().execute(plugin, p.world, 0, 0,
                        () -> checkPinned(p, settings.debug));
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "[WATCHDOG] checkAll dispatch failed", t);
        }
    }

    /** 在世界区域线程内读取并校验种子；任何异常都在此吞掉并清理已卸载世界的 pin。 */
    private void checkPinned(Pinned p, boolean debug) {
        try {
            long now = p.field.getLong(p.level);
            // 0 / -1 表示内部种子尚未就绪，跳过以免误判漂移
            if (isUnready(now)) {
                if (debug) {
                    plugin.getLogger().info("[WATCHDOG] " + p.worldName + " seed not ready (" + now + "), skipped");
                }
                return;
            }
            if (now != p.expected) {
                String msg = "SEED INTEGRITY VIOLATION in world '" + p.worldName + "': expected "
                        + p.expected + " but found " + now;
                plugin.getLogger().warning("[WATCHDOG] " + msg);
                plugin.getAudit().write("WATCHDOG", msg);
                p.field.setLong(p.level, p.expected);
                plugin.getAudit().write("WATCHDOG", "Restored original seed for '" + p.worldName + "'");
            } else if (debug) {
                plugin.getLogger().info("[WATCHDOG] " + p.worldName + " seed intact (" + now + ")");
            }
        } catch (Throwable t) {
            // getLong 抛异常通常意味着世界已卸载：清理 pin，防止资源泄漏与重复告警
            forget(p.worldName);
            if (debug) {
                plugin.getLogger().log(Level.WARNING,
                        "[WATCHDOG] check failed for " + p.worldName + " (pin removed)", t);
            }
        }
    }

    /** 明显未就绪的种子值：0 或 -1。 */
    private static boolean isUnready(long value) {
        return value == 0L || value == -1L;
    }

    public void forget(String worldName) {
        pins.remove(worldName);
    }

    /** 只按字段名白名单定位，绝不按值猜测；多个候选直接拒绝。 */
    private Field findSeedField(Class<?> clazz) {
        Field found = null;
        int candidates = 0;
        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                int mods = f.getModifiers();
                if (f.getType() != long.class || Modifier.isStatic(mods) || Modifier.isFinal(mods)) continue;
                String name = f.getName().toLowerCase(java.util.Locale.ROOT);
                if (!name.contains("seed") || name.contains("level")
                        || name.contains("time") || name.contains("salt")) continue;
                candidates++;
                found = f;
            }
            cur = cur.getSuperclass();
        }
        if (candidates > 1) {
            plugin.getLogger().warning("[WATCHDOG] ambiguous seed fields (" + candidates
                    + "), refusing to pin.");
            return null;
        }
        return found;
    }

    private static final class Pinned {
        final String worldName;
        final World world;
        final Field field;
        final Object level;
        final long expected;

        Pinned(World world, Field field, Object level, long expected) {
            this.world = world;
            this.worldName = world.getName();
            this.field = field;
            this.level = level;
            this.expected = expected;
        }
    }
}
