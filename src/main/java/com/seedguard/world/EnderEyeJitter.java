package com.seedguard.world;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Location;
import org.bukkit.entity.EnderSignal;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

/**
 * Adds a small, secret-derived jitter to the flight target of every thrown
 * Eye of Ender. Vanilla Eyes converge precisely on the (seed-determined)
 * stronghold, so a cracker can triangulate the stronghold coordinate from a
 * few throws and feed it to a seed solver.
 *
 * We keep the jitter bounded (a few blocks) so the Eye still leads the player
 * to the real, relocated stronghold, but no longer converges on an exact point
 * that matches the original seed. All edits run through Folia's entity
 * scheduler, so the entity is always touched on its owning region thread.
 */
public final class EnderEyeJitter implements Listener {

    private final SeedGuardPlugin plugin;
    private final String secret;
    /** (种子,t,半径) -> {dx,dz} 缓存，避免每只眼睛每个 tick 都做两次 SHA-256。 */
    private final ConcurrentHashMap<String, long[]> jitterCache = new ConcurrentHashMap<>();

    public EnderEyeJitter(SeedGuardPlugin plugin, String secret) {
        this.plugin = plugin;
        this.secret = secret;
    }

    /** 仅在 debug 开启时记录带堆栈的失败日志。 */
    private void debugFailure(String message, Throwable t) {
        if (plugin.getSettings().debug) {
            plugin.getLogger().log(Level.WARNING, message, t);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEnderEyeSpawn(EntitySpawnEvent event) {
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.enderEyeJitterEnabled) return;
        if (!(event.getEntity() instanceof EnderSignal eye)) return;
        try {
            Location target = eye.getTargetLocation();
            if (target == null) return;
            int radius = Math.max(0, settings.enderEyeJitterBlocks);
            if (radius == 0) return;

            Location base = target.clone();
            long seed = eye.getWorld().getSeed();
            AtomicInteger tick = new AtomicInteger();
            AtomicReference<ScheduledTask> taskRef = new AtomicReference<>();

            // Re-target periodically via the entity scheduler: the flight path
            // oscillates slightly around the true stronghold instead of converging
            // exactly. Offsets are deterministic from secret+seed+t (unpredictable
            // to a player) but tiny, so the Eye remains usable.
            eye.getScheduler().runAtFixedRate(plugin, taskRef::set, () -> {
                ScheduledTask task = taskRef.get();
                try {
                    // 每次触发都检查开关，toggle off 对存量眼睛立即生效
                    var current = plugin.getSettings();
                    if (!current.generalEnabled || !current.enderEyeJitterEnabled) {
                        if (task != null) task.cancel();
                        taskRef.set(null);
                        return;
                    }
                    if (!eye.isValid()) {
                        if (task != null) task.cancel();
                        taskRef.set(null);
                        return;
                    }

                    int t = tick.incrementAndGet() / 4; // 每 20 tick 触发一次 => 每 ~4s 才变一次方向
                    int r = Math.min(1_000_000, Math.max(0, current.enderEyeJitterBlocks));
                    // 缓存键含半径，防止热改配置后复用旧偏移
                    String key = seed + ":" + t + ":" + r;
                    long[] offset = jitterCache.computeIfAbsent(key, k -> new long[]{
                            Math.floorMod(CryptoUtil.deriveIntSalt(secret, seed, "eye_jx:" + k), 2 * r + 1) - r,
                            Math.floorMod(CryptoUtil.deriveIntSalt(secret, seed, "eye_jz:" + k), 2 * r + 1) - r
                    });
                    // t 随时间无限增长，简单上限防止缓存无界扩张
                    if (jitterCache.size() > 4096) jitterCache.clear();

                    eye.setTargetLocation(base.clone().add(offset[0], 0, offset[1]), true);
                } catch (Throwable failure) {
                    if (task != null) task.cancel();
                    taskRef.set(null);
                    debugFailure("[EYE] jitter task failed", failure);
                }
            }, 20L, 20L);
        } catch (Throwable t) {
            debugFailure("[EYE] failed to start jitter task", t);
        }
    }
}
