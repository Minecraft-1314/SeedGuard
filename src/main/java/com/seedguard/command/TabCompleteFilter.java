package com.seedguard.command;

import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.SimplePacketListenerAbstract;
import com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTabComplete;
import com.seedguard.SeedGuardPlugin;
import com.seedguard.config.Settings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Filters seed-revealing command suggestions out of the server's tab-complete
 * responses at the Netty layer, so players cannot discover /seed (or its
 * namespaced / aliases) by pressing Tab. Also strips suggestions that would
 * complete a blocked command inside an /execute chain.
 *
 * Performance: normalised labels / lower-cased substrings are precomputed and
 * cached, rebuilt only when the config collection references change, so each
 * suggestion only does hash-set / list lookups on the Netty thread.
 */
public final class TabCompleteFilter extends SimplePacketListenerAbstract {

    private final SeedGuardPlugin plugin;

    /** Cached, normalised blocked labels. */
    private volatile Set<String> cachedLabels;
    /** Cached, lower-cased blocked substrings. */
    private volatile List<String> cachedSubstrings;
    /** Config snapshots used to detect a rebuild is required. */
    private volatile Collection<String> cachedBlockedCommands;
    private volatile Collection<String> cachedBlockedSubstrings;

    public TabCompleteFilter(SeedGuardPlugin plugin) {
        super(PacketListenerPriority.HIGHEST);
        this.plugin = plugin;
    }

    @Override
    public void onPacketPlaySend(PacketPlaySendEvent event) {
        try {
            handleSend(event);
        } catch (Throwable t) {
            // 解析/协议异常放行，避免影响正常补全。
            plugin.getLogger().warning("[TAB] 解析补全包异常，已放行: " + safeReason(t));
        }
    }

    private void handleSend(PacketPlaySendEvent event) {
        var settings = plugin.getSettings();
        if (!settings.generalEnabled || !settings.firewallEnabled || !settings.tabCompleteFilter) return;
        if (event.getPacketType() != PacketType.Play.Server.TAB_COMPLETE) return;
        // getUser() 在本类中不参与过滤，仅提前判空以防御性检查。
        if (event.getUser() == null) return;

        WrapperPlayServerTabComplete packet = new WrapperPlayServerTabComplete(event);
        List<WrapperPlayServerTabComplete.CommandMatch> matches = packet.getCommandMatches();
        if (matches == null || matches.isEmpty()) return;

        List<WrapperPlayServerTabComplete.CommandMatch> filtered = new ArrayList<>();
        for (WrapperPlayServerTabComplete.CommandMatch match : matches) {
            String text = match.getText() == null ? "" : match.getText();
            if (shouldFilter(text, settings)) continue;
            filtered.add(match);
        }

        if (filtered.size() != matches.size()) {
            packet.setCommandMatches(filtered);
            event.markForReEncode(true);
            if (settings.debug) {
                plugin.getLogger().info("[TAB] filtered " + (matches.size() - filtered.size())
                        + " seed-related completion(s)");
            }
        }
    }

    private boolean shouldFilter(String text, Settings settings) {
        ensureCache(settings);
        String lower = text.toLowerCase(Locale.ROOT);
        String bare = lower.startsWith("/") ? lower.substring(1) : lower;
        String normalized = SeedCommandAnalyzer.normalizeLabel(bare);
        Set<String> labels = cachedLabels;
        if (labels.contains(normalized)) return true;
        for (String sub : cachedSubstrings) {
            if (lower.contains(sub)) return true;
        }
        return false;
    }

    /** Rebuild the normalised lookup tables when config collection references change. */
    private void ensureCache(Settings settings) {
        Collection<String> commands = settings.blockedCommands;
        Collection<String> substrings = settings.blockedSubstrings;
        if (cachedLabels != null && cachedBlockedCommands == commands
                && cachedBlockedSubstrings == substrings) {
            return;
        }
        Set<String> labels = new HashSet<>();
        if (commands != null) {
            for (String c : commands) {
                String n = SeedCommandAnalyzer.normalizeLabel(c);
                if (!n.isEmpty()) labels.add(n);
            }
        }
        List<String> subs = new ArrayList<>();
        if (substrings != null) {
            for (String s : substrings) {
                if (s != null && !s.isEmpty()) subs.add(s.toLowerCase(Locale.ROOT));
            }
        }
        cachedSubstrings = List.copyOf(subs);
        cachedLabels = Set.copyOf(labels);
        cachedBlockedCommands = commands;
        cachedBlockedSubstrings = substrings;
    }

    private String safeReason(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
