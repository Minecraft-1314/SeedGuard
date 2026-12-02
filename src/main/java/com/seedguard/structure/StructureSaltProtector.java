package com.seedguard.structure;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;
import org.bukkit.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Replaces each StructureSet's placement salt with a secret-derived value so
 * that structure coordinates can no longer be predicted from the world seed by
 * tools such as SeedCrackerX / chunkbase.
 *
 * Uses duck-typed reflection (no hard-coded NMS class names), which is what
 * makes it resilient across Mojang-mapped versions such as 26.3. Derived from
 * the MIT-licensed SeedShield project, rewritten as a standalone module.
 *
 * IMPORTANT: salt changes only affect chunks generated AFTER this runs.
 */
public final class StructureSaltProtector {

    private final SeedGuardPlugin plugin;
    private final Logger logger;
    private final String secret;
    private final boolean logEachSalt;
    private final boolean strongholdRings;
    /** 已应用的世界名 -> 当时的世界种子；同种子重复 reapply 直接跳过，避免强健城环重复写。 */
    private final Map<String, Long> applied = new ConcurrentHashMap<>();

    public StructureSaltProtector(SeedGuardPlugin plugin, String secret,
                                  boolean logEachSalt, boolean strongholdRings) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.secret = secret;
        this.logEachSalt = logEachSalt;
        this.strongholdRings = strongholdRings;
    }

    /** Apply protected salts to a world. Must be called on the owning region thread (WorldInitEvent). */
    public void apply(World world) {
        long worldSeed = world.getSeed();
        Long previous = applied.get(world.getName());
        if (previous != null && previous == worldSeed) return; // 同种子已应用，跳过

        try {
            applySecureSeeds(world, worldSeed);
            applied.put(world.getName(), worldSeed);
        } catch (Throwable t) {
            logger.log(Level.SEVERE, "Failed to apply secure structure salts to world '" + world.getName() + "'", t);
        }
    }

    /** Re-derive salts for an already-loaded world (used by the hot-toggle command). */
    public void reapply(World world) {
        try {
            plugin.getServer().getRegionScheduler().execute(plugin, world, 0, 0, () -> {
                try {
                    apply(world);
                } catch (Throwable t) {
                    logger.log(Level.WARNING, "Reapply failed for world '" + world.getName() + "'", t);
                }
            });
        } catch (Throwable t) {
            logger.log(Level.WARNING, "Failed to schedule reapply for world '" + world.getName() + "'", t);
        }
    }

    private void applySecureSeeds(World world, long worldSeed) throws Exception {
        // Reflection chain: CraftWorld.getHandle() -> ServerLevel.getChunkSource()
        // -> method returning StructureState -> ChunkGeneratorStructureState
        Object serverLevel = world.getClass().getMethod("getHandle").invoke(world);
        Object chunkSource = serverLevel.getClass().getMethod("getChunkSource").invoke(serverLevel);

        Method getGenState = findMethodByReturnType(chunkSource.getClass(), "StructureState");
        if (getGenState == null) {
            logger.severe("Could not find ChunkGeneratorStructureState accessor. Is this a 1.21+ server?");
            return;
        }
        getGenState.setAccessible(true);
        Object structureState = getGenState.invoke(chunkSource);

        List<?> holders = findStructureSetHolders(structureState);
        if (holders == null) {
            logger.severe("Could not locate structure set holders.");
            return;
        }

        Field saltField = null;
        int modified = 0;
        for (Object holder : holders) {
            try {
                Object structureSet = invokeValue(holder);
                if (structureSet == null) continue;

                String setName = resolveStructureSetName(holder);
                if (setName == null) continue; // 反射拿不到名字就跳过，避免 identity hash 造成 salt 漂移

                Object placement = invokePlacement(structureSet);
                if (placement == null) continue;

                if (saltField == null) {
                    saltField = findSaltField(placement.getClass());
                    if (saltField == null) {
                        logger.severe("Could not find 'salt' field in " + placement.getClass().getName());
                        return;
                    }
                    saltField.setAccessible(true);
                }

                int secureSalt = CryptoUtil.deriveIntSalt(secret, worldSeed, setName);
                saltField.setInt(placement, secureSalt);
                if (logEachSalt) {
                    logger.info("  salt: " + setName + " -> " + secureSalt);
                }
                modified++;
            } catch (Throwable t) {
                logger.warning("  Failed to process a structure set: " + t.getMessage());
            }
        }

        logger.info("SeedGuard: applied " + modified + " structure salts to world '" + world.getName() + "'");

        if (strongholdRings) {
            recalculateStrongholdPositions(structureState, holders, worldSeed);
        }
    }

    private void recalculateStrongholdPositions(Object structureState, List<?> holders, long worldSeed) {
        try {
            Field ringPosField = findRingPositionsCacheField(structureState);
            if (ringPosField == null) {
                logger.warning("Could not find stronghold ring positions cache.");
                return;
            }
            ringPosField.setAccessible(true);
            Object rawMap = ringPosField.get(structureState);
            if (!(rawMap instanceof Map<?, ?> ringSource) || ringSource.isEmpty()) {
                logger.warning("Stronghold ring positions cache is missing or empty.");
                return;
            }

            // 校验 map 可变：用唯一哨兵 key 试写后立即撤销，绝不覆盖真实条目
            Object sentinel = new Object();
            try {
                @SuppressWarnings("unchecked")
                Map<Object, Object> probe = (Map<Object, Object>) rawMap;
                probe.putIfAbsent(sentinel, sentinel);
                probe.remove(sentinel);
            } catch (Throwable t) {
                logger.warning("Stronghold ring positions cache is immutable; skipping.");
                return;
            }

            // 精确字段名匹配；找不到就不改任何字段
            Field seedField = findConcentricRingsSeedField(structureState);
            if (seedField == null) {
                logger.warning("Could not find concentricRingsSeed field (name whitelist); skipping.");
                return;
            }
            seedField.setAccessible(true);
            long oldSeed = seedField.getLong(structureState);
            long secureSeed = CryptoUtil.deriveLong(secret, worldSeed, "seedguard_stronghold_rings");

            Method generateRings = findGenerateRingPositionsMethod(structureState);
            if (generateRings == null) {
                logger.warning("Could not find generateRingPositions method.");
                return;
            }
            generateRings.setAccessible(true);

            // 先生成全部 future；只有全部成功才写 seed，再按 putIfAbsent 合并，避免留下不一致状态
            List<Object[]> generated = new ArrayList<>();
            for (Object holder : holders) {
                try {
                    Object structureSet = invokeValue(holder);
                    if (structureSet == null) continue;
                    Object placement = invokePlacement(structureSet);
                    if (placement == null) continue;
                    if (!placement.getClass().getSimpleName().contains("ConcentricRings")) continue;

                    Object future = generateRings.invoke(structureState, holder, placement);
                    if (future == null) continue; // put 前校验：拒绝 null value
                    generated.add(new Object[]{placement, future});
                } catch (Throwable t) {
                    logger.warning("  Stronghold ring generation error: " + t.getMessage());
                }
            }
            if (generated.isEmpty()) {
                logger.warning("No concentric-rings placement generated; seed left unchanged.");
                return;
            }

            seedField.setLong(structureState, secureSeed);
            try {
                @SuppressWarnings("unchecked")
                Map<Object, Object> mutableMap = (Map<Object, Object>) rawMap;
                for (Object[] entry : generated) {
                    Object existing = mutableMap.putIfAbsent(entry[0], entry[1]);
                    if (existing != null && plugin.getSettings().debug) {
                        logger.info("  Stronghold ring positions already cached for " + entry[0]);
                    }
                }
                logger.info("  stronghold rings seed: " + oldSeed + " -> " + secureSeed);
                logger.info("  Stronghold ring positions recalculated (" + generated.size() + " set(s)).");
            } catch (Throwable t) {
                // 写 seed 之后任何失败都回滚，避免 seed 与缓存不一致
                seedField.setLong(structureState, oldSeed);
                logger.log(Level.WARNING, "Stronghold ring write failed; seed rolled back to " + oldSeed, t);
            }
        } catch (Throwable t) {
            logger.log(Level.WARNING, "Failed to recalculate stronghold positions", t);
        }
    }

    // ─── Reflection helpers (duck-typed, Mojang-mapping safe) ──────────────────

    /** 反射失败返回 null，由调用方跳过该 holder；绝不用 identity hash 兜底。 */
    private String resolveStructureSetName(Object holder) {
        try {
            Method unwrapKey = findMethod(holder.getClass(), "unwrapKey");
            if (unwrapKey != null) {
                unwrapKey.setAccessible(true);
                Object optional = unwrapKey.invoke(holder);
                if ((boolean) optional.getClass().getMethod("isPresent").invoke(optional)) {
                    Object resourceKey = optional.getClass().getMethod("get").invoke(optional);
                    for (String name : new String[]{"location", "identifier"}) {
                        Method m = findMethod(resourceKey.getClass(), name);
                        if (m != null) {
                            m.setAccessible(true);
                            return m.invoke(resourceKey).toString();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 遍历父类字段；跳过 null 元素；只在前几个元素通过结构校验后才认定。 */
    private List<?> findStructureSetHolders(Object structureState) throws Exception {
        for (Field f : getAllFields(structureState.getClass())) {
            if (!List.class.isAssignableFrom(f.getType())) continue;
            f.setAccessible(true);
            Object val = f.get(structureState);
            if (!(val instanceof List<?> list) || list.isEmpty()) continue;

            int checked = 0;
            boolean looksValid = false;
            for (Object element : list) {
                if (element == null) continue; // 跳过 null 元素
                if (looksLikeStructureSetHolder(element)) {
                    looksValid = true;
                    break;
                }
                if (++checked >= 3) break; // 只校验前几个元素，避免误判
            }
            if (looksValid) return list;
        }
        return null;
    }

    /** 校验 Holder -> value() -> placement() 结构存在，避免把普通 List 误认为结构集。 */
    private boolean looksLikeStructureSetHolder(Object element) {
        try {
            if (findMethod(element.getClass(), "value") == null) return false;
            Object structureSet = invokeValue(element);
            if (structureSet == null) return false;
            if (findMethod(structureSet.getClass(), "placement") != null) return true;
            for (Method m : structureSet.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().contains("Placement")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private Field findRingPositionsCacheField(Object structureState) throws Exception {
        for (Field f : getAllFields(structureState.getClass())) {
            if (Map.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                Object val = f.get(structureState);
                if (val instanceof Map<?, ?> map && !map.isEmpty()) {
                    Object firstKey = map.keySet().iterator().next();
                    if (firstKey.getClass().getSimpleName().contains("ConcentricRings")) {
                        return f;
                    }
                }
            }
        }
        return null;
    }

    /** 精确候选名匹配，不按值猜、不用 contains("ring")（"string" 也会命中）。 */
    private Field findConcentricRingsSeedField(Object structureState) {
        String[] candidates = {"concentricRingsSeed", "ringsSeed"};
        for (Field f : getAllFields(structureState.getClass())) {
            int mods = f.getModifiers();
            if (f.getType() != long.class || Modifier.isStatic(mods) || Modifier.isFinal(mods)) continue;
            for (String name : candidates) {
                if (f.getName().equalsIgnoreCase(name)) return f;
            }
        }
        return null;
    }

    private Method findGenerateRingPositionsMethod(Object structureState) {
        for (Method m : structureState.getClass().getDeclaredMethods()) {
            if (m.getParameterCount() == 2) {
                Class<?>[] params = m.getParameterTypes();
                if (params[1].getSimpleName().contains("ConcentricRings")) {
                    return m;
                }
            }
        }
        return null;
    }

    private Object invokeValue(Object holder) throws Exception {
        Method m = findMethod(holder.getClass(), "value");
        if (m == null) return null;
        m.setAccessible(true);
        return m.invoke(holder);
    }

    private Object invokePlacement(Object structureSet) throws Exception {
        Method m = findMethod(structureSet.getClass(), "placement");
        if (m == null) {
            for (Method method : structureSet.getClass().getMethods()) {
                if (method.getParameterCount() == 0 && method.getReturnType().getSimpleName().contains("Placement")) {
                    method.setAccessible(true);
                    return method.invoke(structureSet);
                }
            }
            return null;
        }
        m.setAccessible(true);
        return m.invoke(structureSet);
    }

    /** 过滤 static/final；优先精确名 "salt"。 */
    private Field findSaltField(Class<?> clazz) {
        for (Field f : getAllFields(clazz)) {
            int mods = f.getModifiers();
            if (f.getName().equals("salt") && f.getType() == int.class
                    && !Modifier.isStatic(mods) && !Modifier.isFinal(mods)) return f;
        }
        for (Field f : getAllFields(clazz)) {
            int mods = f.getModifiers();
            if (f.getName().toLowerCase(Locale.ROOT).contains("salt") && f.getType() == int.class
                    && !Modifier.isStatic(mods) && !Modifier.isFinal(mods)) return f;
        }
        return null;
    }

    private Method findMethodByReturnType(Class<?> clazz, String returnTypeContains) {
        for (Method m : clazz.getMethods()) {
            if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().contains(returnTypeContains)) {
                return m;
            }
        }
        return null;
    }

    private Method findMethod(Class<?> clazz, String name) {
        Class<?> current = clazz;
        while (current != null) {
            for (Method m : current.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) return m;
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private List<Field> getAllFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            Collections.addAll(fields, current.getDeclaredFields());
            current = current.getSuperclass();
        }
        return fields;
    }
}
