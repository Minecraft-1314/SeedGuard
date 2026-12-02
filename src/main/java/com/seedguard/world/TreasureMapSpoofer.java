package com.seedguard.world;

import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.SimplePacketListenerAbstract;
import com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import com.github.retrooper.packetevents.protocol.item.mapdecoration.MapDecorationType;
import com.github.retrooper.packetevents.protocol.item.mapdecoration.MapDecorationTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration;
import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Randomises treasure/exploration map icon positions at the packet layer so
 * the buried-treasure fingerprint cannot be matched against a seed database.
 *
 * Decoration positions are derived from (player UUID bits + icon type), and the
 * two SHA-256 results per (uuidBits, type) pair are cached in a bounded map so
 * repeatedly sent maps never recompute them.
 */
public final class TreasureMapSpoofer extends SimplePacketListenerAbstract {

    private final SeedGuardPlugin plugin;
    private final String secret;

    /** Cached derived positions: key = uuidBits + ':' + type, value = {nx, ny}. */
    private final Map<String, long[]> saltCache = new ConcurrentHashMap<>();

    public TreasureMapSpoofer(SeedGuardPlugin plugin, String secret) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = plugin;
        this.secret = secret;
    }

    @Override
    public void onPacketPlaySend(PacketPlaySendEvent event) {
        // 支持无条件注册：每次检查总开关与藏宝图开关。
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.treasureMapEnabled) return;
        try {
            handleSend(event);
        } catch (Throwable t) {
            // 解析异常放行，避免影响正常地图包。
            plugin.getLogger().warning("[TREASURE] 处理地图包异常，已放行: " + safeReason(t));
        }
    }

    private void handleSend(PacketPlaySendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.MAP_DATA) return;
        var user = event.getUser();
        if (user == null) return;
        UUID uuid = user.getUUID();
        if (uuid == null) return;
        // 提到循环外，避免每个图标重复 getUser()/getUUID()，并统一判空。
        final long uuidBits = uuid.getLeastSignificantBits();

        WrapperPlayServerMapData packet = new WrapperPlayServerMapData(event);
        List<MapDecoration> decorations = packet.getDecorations();
        if (decorations == null || decorations.isEmpty()) return;

        boolean changed = false;
        List<MapDecoration> spoofed = new ArrayList<>();
        for (MapDecoration d : decorations) {
            MapDecorationType type = d.getType();
            if (isExplorationIcon(type)) {
                long[] pos = positionFor(uuidBits, type);
                byte nx = (byte) pos[0];
                byte ny = (byte) pos[1];
                spoofed.add(new MapDecoration(type, nx, ny, d.getDirection(), d.getDisplayName()));
                changed = true;
            } else {
                spoofed.add(d);
            }
        }
        if (changed) {
            packet.setDecorations(spoofed);
            event.markForReEncode(true);
        }
    }

    /** Derive (and cache) a deterministic pseudo-position for (uuidBits, type). */
    private long[] positionFor(long uuidBits, MapDecorationType type) {
        String key = uuidBits + ":" + type;
        long[] cached = saltCache.get(key);
        if (cached != null) return cached;
        int h1 = CryptoUtil.deriveIntSalt(secret, uuidBits, "mapx:" + type);
        int h2 = CryptoUtil.deriveIntSalt(secret, uuidBits, "mapy:" + type);
        long[] pos = {(-120 + Math.floorMod(h1, 240)), (-120 + Math.floorMod(h2, 240))};
        if (saltCache.size() > 4096) saltCache.clear();
        saltCache.put(key, pos);
        return pos;
    }

    private boolean isExplorationIcon(MapDecorationType type) {
        if (type == null) return false;
        return type == MapDecorationTypes.RED_X
                || type == MapDecorationTypes.MANSION
                || type == MapDecorationTypes.MONUMENT
                || type.isExplorationMapElement();
    }

    private String safeReason(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
