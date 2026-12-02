package com.seedguard.network;

import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import com.github.retrooper.packetevents.event.SimplePacketListenerAbstract;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import com.seedguard.SeedGuardPlugin;

import java.util.UUID;

/**
 * Rewrites the hashedSeed field of JOIN_GAME and RESPAWN packets at the Netty
 * layer, so the client's own biome/structure/slime calculations use a fake
 * seed instead of the real world seed.
 *
 * A failure to parse or rewrite a packet never propagates to the Netty event
 * loop: exceptions are logged and the packet is left untouched.
 */
public final class PacketProtectionListener extends SimplePacketListenerAbstract {

    private final SeedGuardPlugin plugin;
    private final FakeSeedManager seeds;

    public PacketProtectionListener(SeedGuardPlugin plugin, FakeSeedManager seeds) {
        super(PacketListenerPriority.NORMAL);
        this.plugin = plugin;
        this.seeds = seeds;
    }

    @Override
    public void onPacketPlaySend(PacketPlaySendEvent event) {
        // 支持无条件注册：每次都检查总开关与假种子开关，toggle fake off 后立即失效。
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.fakeSeedEnabled) return;
        try {
            handleSend(event, settings.debug);
        } catch (Throwable t) {
            // 异常放行，绝不让解析失败影响正常玩家的登录/重生。
            plugin.getLogger().warning("[PE] 重写 hashedSeed 异常，已放行: " + safeReason(t));
        }
    }

    private void handleSend(PacketPlaySendEvent event, boolean debug) {
        var user = event.getUser();
        if (user == null) return;
        UUID uuid = user.getUUID();

        if (event.getPacketType() == PacketType.Play.Server.JOIN_GAME) {
            long fake = seeds.getSeed(uuid);
            WrapperPlayServerJoinGame packet = new WrapperPlayServerJoinGame(event);
            long original = packet.getHashedSeed();
            packet.setHashedSeed(fake);
            event.markForReEncode(true);
            if (debug) {
                plugin.getLogger().info("[PE] JOIN_GAME hashedSeed " + original + " -> " + fake + " for " + uuid);
            }
        } else if (event.getPacketType() == PacketType.Play.Server.RESPAWN) {
            WrapperPlayServerRespawn packet = new WrapperPlayServerRespawn(event);
            long original = packet.getHashedSeed();
            long fake = seeds.getSeed(uuid);
            packet.setHashedSeed(fake);
            event.markForReEncode(true);
            if (debug) {
                plugin.getLogger().info("[PE] RESPAWN hashedSeed " + original + " -> " + fake + " for " + uuid);
            }
        }
    }

    private String safeReason(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
