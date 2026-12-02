package com.seedguard.command;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure, dependency-free recursive command analyser.
 *
 * Its job is to decide whether a raw client command line would reveal or
 * indirectly invoke a seed-revealing command, in particular through arbitrarily
 * nested {@code /execute ... run execute ... run seed} chains, namespaced labels
 * ({@code minecraft:seed}), quoted NBT/JSON arguments and sub-command wrappers.
 *
 * Kept free of Bukkit/PacketEvents types on purpose so it can be unit-tested
 * exhaustively. {@link SeedCommandFirewall} delegates to this class.
 */
public final class SeedCommandAnalyzer {

    private static final int MAX_DEPTH = 64;

    private SeedCommandAnalyzer() {
    }

    /** Immutable rule set derived from configuration. */
    public static final class Rules {
        public final Set<String> blockedLabels;
        public final List<String> blockedSubstrings;
        public final boolean blockExecuteWrappers;

        public Rules(Collection<String> blockedCommands, Collection<String> blockedSubstrings,
                     boolean blockExecuteWrappers) {
            Set<String> labels = new HashSet<>();
            if (blockedCommands != null) {
                for (String c : blockedCommands) {
                    String n = normalizeLabel(c);
                    if (!n.isEmpty()) labels.add(n);
                }
            }
            this.blockedLabels = Set.copyOf(labels);

            List<String> subs = new ArrayList<>();
            if (blockedSubstrings != null) {
                for (String s : blockedSubstrings) {
                    if (s == null || s.isEmpty()) continue;
                    subs.add(s.toLowerCase(Locale.ROOT));
                }
            }
            this.blockedSubstrings = List.copyOf(subs);
            this.blockExecuteWrappers = blockExecuteWrappers;
        }
    }

    /** Main entry point: is this raw command line blocked? */
    public static boolean isBlocked(String raw, Rules rules) {
        // 防御性长度上限：超长/畸形输入直接放行，避免恶意巨包消耗 CPU 与内存。
        if (raw == null || raw.length() > 2048) return false;
        String line = stripLeadingSlashes(raw.trim());
        if (line.isEmpty()) return false;
        List<String> tokens = tokenize(line);
        if (tokens.isEmpty()) return false;
        return analyzeCommand(tokens, rules, 0);
    }

    /** Recursively analyse one command token sequence. */
    private static boolean analyzeCommand(List<String> tokens, Rules rules, int depth) {
        if (tokens.isEmpty() || depth >= MAX_DEPTH) return false;
        String label = normalizeLabel(tokens.get(0));

        // 1) The command label itself is blocked (covers /seed, /minecraft:seed, /ns:seed).
        if (rules.blockedLabels.contains(label)) return true;

        // 2) Any token contains a blocked substring (e.g. "minecraft:seed", "world_seed")
        //    even when hidden inside NBT / JSON / selector arguments.
        for (String sub : rules.blockedSubstrings) {
            for (String token : tokens) {
                if (token.toLowerCase(Locale.ROOT).contains(sub)) return true;
            }
        }

        // 3) Recursively unwrap /execute ... run <subcommand> chains.
        if (rules.blockExecuteWrappers && label.equals("execute")) {
            return analyzeExecute(tokens, rules, depth + 1);
        }
        return false;
    }

    /**
     * Find every {@code run} keyword and recursively analyse the command that
     * follows it. Multiple / nested run keywords are handled (e.g. an execute
     * whose sub-command is itself another execute).
     */
    private static boolean analyzeExecute(List<String> tokens, Rules rules, int depth) {
        if (depth >= MAX_DEPTH) return false;
        for (int i = 1; i < tokens.size(); i++) {
            String token = tokens.get(i).toLowerCase(Locale.ROOT);
            if (!token.equals("run")) continue;
            if (i + 1 >= tokens.size()) return false;
            List<String> sub = tokens.subList(i + 1, tokens.size());
            if (analyzeCommand(sub, rules, depth)) return true;
        }
        return false;
    }

    /**
     * Split a command line into tokens, honouring single/double quotes and
     * backslash escapes so that seed-looking text inside NBT/JSON is kept as a
     * single argument and never mistaken for a command label.
     */
    public static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) {
                cur.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    /**
     * Normalise a command label: strip leading slashes, lowercase, and drop the
     * namespace prefix so {@code minecraft:seed}, {@code seedguard:seed} and
     * {@code seed} all resolve to {@code seed}.
     */
    public static String normalizeLabel(String s) {
        if (s == null) return "";
        String x = stripLeadingSlashes(s.trim()).toLowerCase(Locale.ROOT);
        int colon = x.lastIndexOf(':');
        if (colon >= 0 && colon < x.length() - 1) x = x.substring(colon + 1);
        return x;
    }

    private static String stripLeadingSlashes(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == '/') i++;
        return s.substring(i);
    }
}
