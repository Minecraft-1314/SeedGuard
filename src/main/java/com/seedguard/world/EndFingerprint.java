package com.seedguard.world;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkPopulateEvent;

import java.util.logging.Level;

/**
 * Randomises End-dimension fingerprints that crackers read from screenshots:
 *  - obsidian pillar (End spike) cap heights - a fixed per-seed pattern
 *  - End city "new purple glass" blocks (fixed ~25% per city)
 *
 * All block edits are scheduled through Folia's region scheduler so they run
 * on the chunk's owning thread. Edits are ADDITIVE only (we never break a
 * pillar body), so even a mis-detection cannot corrupt terrain.
 */
public final class EndFingerprint implements Listener {

    /** 末地城紫玻璃可选的羊毛颜色；提到静态常量，避免每个方块都新建数组。 */
    private static final Material[] COLORS = {
            Material.WHITE_WOOL, Material.ORANGE_WOOL, Material.MAGENTA_WOOL,
            Material.LIGHT_BLUE_WOOL, Material.YELLOW_WOOL, Material.LIME_WOOL,
            Material.PINK_WOOL, Material.GRAY_WOOL, Material.CYAN_WOOL,
            Material.PURPLE_WOOL, Material.BLUE_WOOL, Material.BROWN_WOOL
    };

    private final SeedGuardPlugin plugin;
    private final String secret;

    public EndFingerprint(SeedGuardPlugin plugin, String secret) {
        this.plugin = plugin;
        this.secret = secret;
    }

    /** 仅在 debug 开启时记录带堆栈的失败日志，避免运行时刷屏。 */
    private void debugFailure(String message, Throwable t) {
        if (plugin.getSettings().debug) {
            plugin.getLogger().log(Level.WARNING, message, t);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkPopulate(ChunkPopulateEvent event) {
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.endFingerprintEnabled) return;
        try {
            World world = event.getWorld();
            if (world.getEnvironment() != World.Environment.THE_END) return;

            Chunk chunk = event.getChunk();
            int cx = chunk.getX();
            int cz = chunk.getZ();

            // Schedule on the owning region thread for this chunk.
            plugin.getServer().getRegionScheduler().execute(plugin, world, cx, cz, () -> {
                try {
                    // 区块可能在处理前卸载；先确认已加载再动方块
                    if (!chunk.isLoaded()) return;
                    long seed = world.getSeed();
                    if (settings.debug) {
                        plugin.getLogger().info("[END] processing chunk " + cx + "," + cz);
                    }
                    if (settings.endSpikeHeights) {
                        randomiseEndSpikeHeights(chunk, seed, cx, cz);
                    }
                    if (settings.endCityGlass) {
                        randomiseEndCityGlass(chunk, seed, cx, cz);
                    }
                } catch (Throwable t) {
                    debugFailure("[END] failed to process chunk " + cx + "," + cz, t);
                }
            });
        } catch (Throwable t) {
            debugFailure("[END] onChunkPopulate failed", t);
        }
    }

    /**
     * End spikes are obsidian columns capped with bedrock; their cap heights
     * form a fixed per-seed sequence ({@code 76,79,82,...,103}) that uniquely
     * fingerprints a seed from a single screenshot.
     *
     * We append a secret-derived 1-3 extra blocks on top of each cap (keyed by
     * the pillar's angular sector, so every column of a pillar grows by the
     * same amount). ADDITIVE only - the original terrain is never removed, so
     * the observed height sequence no longer matches any real seed while the
     * pillar stays intact and findable.
     */
    private void randomiseEndSpikeHeights(Chunk chunk, long seed, int cx, int cz) {
        try {
            if (!chunk.isLoaded()) return;
            int changed = 0;
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    // long 运算，防止大坐标平方和溢出为负数导致误判
                    long worldX = (long) cx * 16 + x;
                    long worldZ = (long) cz * 16 + z;
                    long dist2 = worldX * worldX + worldZ * worldZ;
                    // Spikes ring the central island; skip the island itself.
                    if (dist2 < 40L * 40L || dist2 > 150L * 150L) continue;

                    // Find the topmost bedrock cap (bedrock with air above) in the
                    // pillar-height band, then confirm obsidian below the cap.
                    for (int y = 110; y >= 70; y--) {
                        Block cap = chunk.getBlock(x, y, z);
                        if (cap.getType() != Material.BEDROCK) continue;
                        if (y < 128 && chunk.getBlock(x, y + 1, z).getType() != Material.AIR) continue;

                        boolean isPillar = false;
                        for (int yy = y - 1; yy >= y - 4; yy--) {
                            Material m = chunk.getBlock(x, yy, z).getType();
                            if (m == Material.OBSIDIAN) { isPillar = true; break; }
                            if (m != Material.BEDROCK) break;
                        }
                        if (!isPillar) continue;

                        double angle = Math.atan2(worldZ, worldX);
                        int sector = (int) Math.floor(((angle + Math.PI) / (2.0 * Math.PI)) * 10.0);
                        sector = Math.max(0, Math.min(9, sector));
                        int hash = CryptoUtil.deriveIntSalt(secret, seed, "spike:" + sector);
                        int extra = 1 + Math.floorMod(hash, 3); // 1..3 extra blocks

                        // Stack upward: obsidian shaft, bedrock on top. Only ever
                        // fill AIR, so we cannot destroy an existing block.
                        for (int k = 1; k <= extra; k++) {
                            Block target = chunk.getBlock(x, y + k, z);
                            if (target.getType() != Material.AIR) continue;
                            // setType 前二次确认目标块仍是 AIR，绝不覆盖已有方块
                            if (chunk.getBlock(x, y + k, z).getType() != Material.AIR) continue;
                            target.setType(k == extra ? Material.BEDROCK : Material.OBSIDIAN);
                        }
                        changed++;
                        break;
                    }
                }
            }
            if (changed > 0 && plugin.getSettings().debug) {
                plugin.getLogger().info("[END] grew " + changed + " spike cap columns in " + cx + "," + cz);
            }
        } catch (Throwable t) {
            debugFailure("[END] spike randomisation failed in " + cx + "," + cz, t);
        }
    }

    /** Replace purple glass in an End city with a random wool colour. */
    private void randomiseEndCityGlass(Chunk chunk, long seed, int cx, int cz) {
        try {
            if (!chunk.isLoaded()) return;
            int changed = 0;
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 40; y < 128; y++) {
                        Block block = chunk.getBlock(x, y, z);
                        if (block.getType() == Material.PURPLE_STAINED_GLASS) {
                            // setType 前二次确认仍为紫玻璃，避免覆盖其它逻辑已改动的方块
                            if (block.getType() != Material.PURPLE_STAINED_GLASS) continue;
                            int hash = CryptoUtil.deriveIntSalt(secret, seed,
                                    "glass:" + cx + ":" + cz + ":" + x + ":" + y + ":" + z);
                            block.setType(COLORS[Math.floorMod(hash, COLORS.length)]);
                            changed++;
                        }
                    }
                }
            }
            if (changed > 0 && plugin.getSettings().debug) {
                plugin.getLogger().info("[END] randomised " + changed + " glass blocks in " + cx + "," + cz);
            }
        } catch (Throwable t) {
            debugFailure("[END] glass randomisation failed in " + cx + "," + cz, t);
        }
    }
}
