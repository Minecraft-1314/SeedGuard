package com.seedguard.command;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SeedCommandAnalyzerTest {

    private final SeedCommandAnalyzer.Rules rules = new SeedCommandAnalyzer.Rules(
            List.of("seed", "seedguard:seed"),
            List.of("minecraft:seed", "world_seed"),
            true);

    private boolean blocked(String cmd) {
        return SeedCommandAnalyzer.isBlocked(cmd, rules);
    }

    @Test
    void directSeedCommandsBlocked() {
        assertTrue(blocked("seed"));
        assertTrue(blocked("/seed"));
        assertTrue(blocked("  /SEED  "));
        assertTrue(blocked("minecraft:seed"));
        assertTrue(blocked("seedguard:seed"));
        assertTrue(blocked("/minecraft:seed"));
    }

    @Test
    void harmlessCommandsAllowed() {
        assertFalse(blocked("help"));
        assertFalse(blocked("list"));
        assertFalse(blocked("say hello world"));
        assertFalse(blocked("seedling"));
        assertFalse(blocked(""));
    }

    @Test
    void substringRulesBlockHiddenSeed() {
        assertTrue(blocked("data get storage foo minecraft:seed"));
        assertTrue(blocked("say world_seed is here"));
    }

    @Test
    void executeWrappersBlocked() {
        assertTrue(blocked("execute as @a run seed"));
        assertTrue(blocked("execute at @s in overworld run seed"));
        assertTrue(blocked("/execute positioned 0 0 0 run minecraft:seed"));
        assertTrue(blocked("execute as @a run say world_seed"));
    }

    @Test
    void deeplyNestedExecuteBlocked() {
        assertTrue(blocked("execute as @a run execute at @s run execute in overworld run seed"));
        assertTrue(blocked("execute run execute run execute run execute run seed"));
    }

    @Test
    void quoteAwareTokenizationKeepsSubstringsIntact() {
        assertTrue(blocked("say \"minecraft:seed\""));
        assertTrue(blocked("execute as @a run say \"world_seed\""));
    }

    @Test
    void normalizeLabelStripsNamespaceAndSlashes() {
        assertEquals("seed", SeedCommandAnalyzer.normalizeLabel("/minecraft:seed"));
        assertEquals("seed", SeedCommandAnalyzer.normalizeLabel("SeedGuard:SEED"));
        assertEquals("execute", SeedCommandAnalyzer.normalizeLabel("/execute"));
    }

    @Test
    void tokenizerHonoursQuotesAndEscapes() {
        List<String> t = SeedCommandAnalyzer.tokenize("say \"hello world\" foo\\ bar");
        assertEquals(List.of("say", "hello world", "foo bar"), t);
    }

    @Test
    void runKeywordOnlyInsideExecuteIsInspected() {
        assertFalse(blocked("say run seed"));
        assertTrue(blocked("execute as @a run seed"));
    }
}
