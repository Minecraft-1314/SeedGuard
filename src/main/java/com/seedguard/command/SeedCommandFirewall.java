package com.seedguard.command;

import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.SimplePacketListenerAbstract;
import com.github.retrooper.packetevents.event.simple.PacketPlayReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommand;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommandUnsigned;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatMessage;
import com.seedguard.SeedGuardPlugin;
import com.seedguard.config.Settings;
import com.seedguard.util.AuditLog;
import org.bukkit.entity.Player;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Blocks /seed and every nested {@code /execute ... run seed} wrapper at the
 * Netty layer via PacketEvents. Intercepts signed/unsigned command packets and
 * plain chat messages beginning with '/', before the server dispatches them.
 *
 * The recursive command analysis lives in {@link SeedCommandAnalyzer} (pure,
 * unit-tested); this class only extracts the raw command from the packet and
 * applies the configured reaction.
 *
 * Folia notes: packet cancellation happens synchronously on the Netty thread;
 * only player-facing actions (messages / kicks) are hopped onto the player's
 * entity scheduler. Parse failures fail open so normal players are never hurt.
 */
public final class SeedCommandFirewall extends SimplePacketListenerAbstract {

    private final SeedGuardPlugin plugin;
    private final AuditLog audit;
    private final Map<UUID, ConcurrentLinkedDeque<Long>> attempts = new ConcurrentHashMap<>();

    /** Cached analyser rules; rebuilt only when the underlying config changes. */
    private volatile SeedCommandAnalyzer.Rules cachedRules;
    /** Config collection references snapshot, used to detect a rebuild is required. */
    private volatile Collection<String> cachedBlockedCommands;
    private volatile Collection<String> cachedBlockedSubstrings;
    private volatile boolean cachedBlockExecuteWrappers;

    public SeedCommandFirewall(SeedGuardPlugin plugin, AuditLog audit) {
        super(PacketListenerPriority.HIGHEST);
        this.plugin = plugin;
        this.audit = audit;
    }

    @Override
    public void onPacketPlayReceive(PacketPlayReceiveEvent event) {
        try {
            handleReceive(event);
        } catch (Throwable t) {
            // 解析/协议异常绝不能误伤正常玩家：放行并留痕，避免 Netty 线程抛出未捕获异常。
            plugin.getLogger().warning("[FIREWALL] 解析入站包异常，已放行: " + safeReason(t));
        }
    }

    private void handleReceive(PacketPlayReceiveEvent event) {
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.firewallEnabled) return;

        String command;
        if (event.getPacketType() == PacketType.Play.Client.CHAT_COMMAND) {
            command = new WrapperPlayClientChatCommand(event).getCommand();
        } else if (event.getPacketType() == PacketType.Play.Client.CHAT_COMMAND_UNSIGNED) {
            command = new WrapperPlayClientChatCommandUnsigned(event).getCommand();
        } else if (event.getPacketType() == PacketType.Play.Client.CHAT_MESSAGE) {
            String msg = new WrapperPlayClientChatMessage(event).getMessage();
            if (msg == null || !msg.startsWith("/")) return;
            command = msg.substring(1);
        } else {
            return;
        }

        if (!isBlocked(command, settings)) return;

        Player player = event.getPlayer();

        // 最先检查 bypass：有权限的玩家一律放行，包括 /seed 显示命令。
        // 放行判断必须同步完成，否则包已被处理，因此权限检查留在 Netty 线程。
        if (player != null && player.hasPermission(settings.bypassPermission)) {
            event.setCancelled(false);
            return;
        }

        // /seed (and its namespace variants) is special: instead of a hard
        // block, admins see the real seed and ordinary players see their own
        // fake seed. This is handled here at the Netty layer because the
        // firewall intercepts before Bukkit command events fire.
        if (isSeedDisplayCommand(command) && player != null) {
            if (player.hasPermission("seedguard.admin")) {
                // 包拦截必须在 Netty 线程同步；消息发送切到玩家实体线程。
                event.setCancelled(true);
                player.getScheduler().run(plugin, task -> {}, () -> {
                    player.sendMessage(plugin.color("&6[SeedGuard] 真实世界种子: &f" + plugin.getServerSeed()));
                    player.sendMessage(plugin.color("&e输入 &f/seedguard gui &e查看结构地址与全部配置。"));
                });
                return;
            }
            if (settings.guiPlayerFakeSeed) {
                event.setCancelled(true);
                // showFakeSeed 内部由主类切线程，这里调用点保持不变。
                plugin.showFakeSeed(player);
                return;
            }
        }

        // 通用拦截：Netty 线程同步取消， denial 消息切到实体线程。
        event.setCancelled(true);
        if (player != null) {
            Settings snapshot = settings;
            String rawCommand = command;
            player.getScheduler().run(plugin, task -> {},
                    () -> player.sendMessage(plugin.color(snapshot.denyMessage)));
            recordAttempt(player, rawCommand);
        } else {
            var user = event.getUser();
            plugin.getLogger().info("[FIREWALL] Blocked command from "
                    + (user == null ? "<unknown>" : user.getUUID()) + ": " + command);
        }
    }

    /** True when the command line is a bare /seed display request. */
    private boolean isSeedDisplayCommand(String raw) {
        String first = raw.trim();
        int sp = first.indexOf(' ');
        if (sp >= 0) first = first.substring(0, sp);
        first = first.startsWith("/") ? first.substring(1) : first;
        first = first.toLowerCase();
        if (first.contains(":")) first = first.substring(first.lastIndexOf(':') + 1);
        return first.equals("seed");
    }

    /** Determine whether a raw command line is blocked by config rules (recursively). */
    public boolean isBlocked(String raw, Settings settings) {
        SeedCommandAnalyzer.Rules rules = cachedRules;
        Collection<String> commands = settings.blockedCommands;
        Collection<String> substrings = settings.blockedSubstrings;
        boolean wrappers = settings.blockExecuteWrappers;
        if (rules == null || cachedBlockedCommands != commands
                || cachedBlockedSubstrings != substrings
                || cachedBlockExecuteWrappers != wrappers) {
            rules = new SeedCommandAnalyzer.Rules(commands, substrings, wrappers);
            cachedRules = rules;
            cachedBlockedCommands = commands;
            cachedBlockedSubstrings = substrings;
            cachedBlockExecuteWrappers = wrappers;
        }
        return SeedCommandAnalyzer.isBlocked(raw, rules);
    }

    private void recordAttempt(Player player, String command) {
        Settings settings = plugin.getSettings();
        if (settings.logBlockedCommands) {
            audit.write("FIREWALL", player.getName() + " (" + player.getUniqueId()
                    + ") tried blocked command: /" + command);
        }
        plugin.getMonitor().recordSuspicion(player.getUniqueId());

        if (settings.kickAfterAttempts > 0) {
            long now = System.currentTimeMillis();
            ConcurrentLinkedDeque<Long> times =
                    attempts.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentLinkedDeque<>());
            long cutoff = now - settings.kickWindowSeconds * 1000L;
            while (!times.isEmpty() && times.peekFirst() < cutoff) times.pollFirst();
            times.addLast(now);
            if (times.size() >= settings.kickAfterAttempts) {
                times.clear();
                // kickPlayer 是玩家 API，切到玩家实体线程执行。
                player.getScheduler().run(plugin, task -> {},
                        () -> player.kickPlayer(plugin.color(settings.denyMessage)));
            }
        }
    }

    /** Remove per-player attempt history when the player quits. */
    public void forget(UUID uuid) {
        attempts.remove(uuid);
    }

    private String safeReason(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
