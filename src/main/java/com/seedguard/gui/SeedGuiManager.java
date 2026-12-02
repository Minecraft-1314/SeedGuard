package com.seedguard.gui;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.config.Settings;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.StructureType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chinese-language in-game GUI for SeedGuard-Folia.
 *
 * All scheduling is done through Folia's APIs:
 *  - GUIs are opened via the player's own entity scheduler
 *  - chat input (async) is applied back on the player's entity scheduler
 *  - structure lookups run on the player's region thread (world access)
 *
 * The admin GUI exposes every config.yml option plus the real world seed and
 * nearest-structure coordinates. Ordinary players have no GUI; /seed shows
 * their fake seed as plain text (handled at the Netty firewall layer).
 */
public final class SeedGuiManager implements Listener {

    private final SeedGuardPlugin plugin;
    private final Map<UUID, PendingEdit> pendingEdits = new ConcurrentHashMap<>();
    private final Map<UUID, GuiHolder> openMenus = new ConcurrentHashMap<>();

    private static final String TITLE_MAIN = "SeedGuard · 控制面板";
    private static final String TITLE_GROUP = "SeedGuard · 配置";
    private static final String TITLE_INFO = "SeedGuard · 信息";

    /** 结构地址查询：最多展示的种类与槽位。半径与缓存避免重复的重型 locate 调用。 */
    private static final int[] STRUCTURE_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
    private static final int STRUCTURE_RADIUS = 1000;
    private static final long STRUCTURE_CACHE_MS = 300_000L;
    private static final Map<String, CachedStructure> STRUCTURE_CACHE = new ConcurrentHashMap<>();

    private static final class CachedStructure {
        final Location location;
        final long expiresAt;

        CachedStructure(Location location, long expiresAt) {
            this.location = location;
            this.expiresAt = expiresAt;
        }
    }

    public SeedGuiManager(SeedGuardPlugin plugin) {
        this.plugin = plugin;
    }

    // ─── Opening ──────────────────────────────────────────────────────────────

    /** Open the admin control panel (permission checked by caller). */
    public void openAdmin(Player player) {
        try {
            player.getScheduler().run(plugin, task -> {}, () -> {
                try {
                    GuiHolder holder = new GuiHolder("main", null);
                    Inventory inv = Bukkit.createInventory(holder, 54, Component.text(TITLE_MAIN));
                    holder.inventory = inv;
                    fillMain(inv);
                    openMenus.put(player.getUniqueId(), holder);
                    player.openInventory(inv);
                } catch (Throwable t) {
                    reportGuiError(player, "打开主面板", t);
                }
            });
        } catch (Throwable t) {
            reportGuiError(player, "调度主面板", t);
        }
    }

    private void openGroup(Player player, String group) {
        try {
            GuiHolder holder = new GuiHolder("group", group);
            Inventory inv = Bukkit.createInventory(holder, 54, Component.text(TITLE_GROUP + " · " + nameOf(group)));
            holder.inventory = inv;
            fillGroup(player, inv, group);
            openMenus.put(player.getUniqueId(), holder);
            player.openInventory(inv);
        } catch (Throwable t) {
            reportGuiError(player, "打开配置分组", t);
        }
    }

    private void openStructures(Player player) {
        try {
            GuiHolder holder = new GuiHolder("structures", null);
            Inventory inv = Bukkit.createInventory(holder, 54, Component.text(TITLE_INFO + " · 结构地址"));
            holder.inventory = inv;
            fillStructures(inv, player);
            openMenus.put(player.getUniqueId(), holder);
            player.openInventory(inv);
        } catch (Throwable t) {
            reportGuiError(player, "打开结构地址", t);
        }
    }

    /** Centralised GUI failure reporting: log the cause with stack trace and tell the player. */
    private void reportGuiError(Player player, String stage, Throwable t) {
        plugin.getLogger().log(java.util.logging.Level.WARNING,
                "[GUI] " + stage + "失败 (" + player.getName() + "): " + t, t);
        try {
            player.sendMessage(plugin.color("&c[SeedGuard] GUI " + stage + "失败，请查看控制台日志。"));
        } catch (Throwable ignored) {
            // 玩家已离线或消息通道异常时只保留控制台日志
        }
    }

    // ─── Drawing ──────────────────────────────────────────────────────────────

    private void fillMain(Inventory inv) {
        for (int i = 0; i < 54; i++) inv.setItem(i, pane());
        inv.setItem(10, button(Material.GOLD_INGOT, "§e§l真实世界种子",
                "§7点击：管理可见的真实种子",
                "§7种子: §f" + plugin.getServerSeed()));
        inv.setItem(11, button(Material.MAP, "§b§l附近结构地址",
                "§7点击：查询当前世界主要结构坐标",
                "§7（数据来自服务端真实世界）"));
        inv.setItem(12, button(Material.WHEAT_SEEDS, "§a§l我的假种子",
                "§7点击：查看客户端使用的假种子"));

        List<String> groups = List.copyOf(GuiConfigOption.groups().keySet());
        int[] slots = {18, 19, 20, 21, 22, 23, 27, 28, 29, 30, 31, 32};
        for (int i = 0; i < groups.size() && i < slots.length; i++) {
            String g = groups.get(i);
            inv.setItem(slots[i], button(Material.BOOK, "§6§l" + nameOf(g),
                    "§7点击：配置「" + nameOf(g) + "」",
                    "§7共 " + GuiConfigOption.ofGroup(g).size() + " 项"));
        }
        inv.setItem(49, button(Material.BARRIER, "§c§l关闭", "§7点击关闭"));
        inv.setItem(50, button(Material.ANVIL, "§b§l保存并重载配置",
                "§7点击：保存 config.yml 并重载",
                "§7（部分改动需重启才生效）"));
    }

    private void fillGroup(Player player, Inventory inv, String group) {
        for (int i = 0; i < 54; i++) inv.setItem(i, pane());
        List<GuiConfigOption> opts = GuiConfigOption.ofGroup(group);
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
        for (int i = 0; i < opts.size() && i < slots.length; i++) {
            GuiConfigOption o = opts.get(i);
            inv.setItem(slots[i], optionIcon(player, o));
        }
        inv.setItem(48, button(Material.BARRIER, "§c§l返回主菜单", "§7"));
        inv.setItem(49, button(Material.ANVIL, "§b§l保存并重载配置", "§7"));
    }

    private void fillStructures(Inventory inv, Player player) {
        for (int i = 0; i < 54; i++) inv.setItem(i, pane());
        inv.setItem(48, button(Material.BARRIER, "§c§l返回主菜单", "§7"));
        // 结构查询是重操作：分批（每 tick 一个）+ 缓存，避免单次点击阻塞整个 region 线程。
        List<StructureType> types = new ArrayList<>(StructureType.getStructureTypes().values());
        for (int i = 0; i < STRUCTURE_SLOTS.length && i < types.size(); i++) {
            inv.setItem(STRUCTURE_SLOTS[i], button(Material.COMPASS, "§7查询中...", "§7后台逐项加载"));
        }
        scheduleStructureLookup(player, inv, types, 0);
    }

    /** 逐 tick 查询一个结构的真实地址，命中缓存则直接复用。 */
    private void scheduleStructureLookup(Player player, Inventory inv, List<StructureType> types, int index) {
        if (index >= types.size() || index >= STRUCTURE_SLOTS.length) return;
        if (!openMenus.containsKey(player.getUniqueId())) return; // 玩家已关闭界面
        player.getScheduler().run(plugin, task -> {}, () -> {
            try {
                StructureType t = types.get(index);
                String key = player.getWorld().getName() + ":" + t.getKey().getKey();
                CachedStructure cached = STRUCTURE_CACHE.get(key);
                Location loc;
                if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
                    loc = cached.location;
                } else {
                    loc = player.getWorld().locateNearestStructure(player.getLocation(), t, STRUCTURE_RADIUS, false);
                    STRUCTURE_CACHE.put(key, new CachedStructure(loc, System.currentTimeMillis() + STRUCTURE_CACHE_MS));
                }
                String locText = loc == null ? "§c附近未找到"
                        : ("§aX=" + loc.getBlockX() + " Y=" + loc.getBlockY() + " Z=" + loc.getBlockZ());
                inv.setItem(STRUCTURE_SLOTS[index], button(Material.COMPASS, "§b" + t.getName(), "§7" + locText));
            } catch (Throwable ignored) {
                // 单项查询失败不影响其它项
            }
            scheduleStructureLookup(player, inv, types, index + 1);
        });
    }

    private ItemStack optionIcon(Player player, GuiConfigOption o) {
        Object value = plugin.getConfig().get(o.path);
        String shown = value == null ? "§c(未设置)" : "§f" + value;
        Material mat = switch (o.type) {
            case BOOL -> value instanceof Boolean b && b ? Material.LIME_DYE : Material.RED_DYE;
            case INT, LONG -> Material.CLOCK;
            case LIST -> Material.CHEST;
            case STRING -> Material.NAME_TAG;
            case ENUM -> Material.REPEATER;
        };
        List<String> lore = new ArrayList<>();
        lore.add("§7当前: " + shown);
        lore.add("§8" + o.lore);
        if (o.type == GuiConfigOption.Type.BOOL) lore.add("§e左键：开 / 关");
        else if (o.type == GuiConfigOption.Type.ENUM) lore.add("§e左键：循环切换");
        else lore.add("§e左键：在聊天栏输入新值");
        return button(mat, "§6" + o.label, lore.toArray(String[]::new));
    }

    // ─── Clicks ───────────────────────────────────────────────────────────────

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getInventory().getHolder() instanceof GuiHolder holder)) return;
        event.setCancelled(true);
        try {
        ItemStack item = event.getCurrentItem();
        if (item == null || item.getType() == Material.AIR) return;
        if (event.getClick() != ClickType.LEFT) return;

        switch (holder.menu) {
            case "main" -> {
                int slot = event.getSlot();
                if (slot == 10) {
                    player.sendMessage(plugin.color("&6[SeedGuard] 真实世界种子: &f" + plugin.getServerSeed()));
                } else if (slot == 11) {
                    openStructures(player);
                } else if (slot == 12) {
                    player.sendMessage(plugin.color("&a[SeedGuard] 你的客户端种子: &f"
                            + (plugin.getFakeSeed() != null
                            ? plugin.getFakeSeed().getSeed(player.getUniqueId()) : plugin.getServerSeed())));
                } else if (slot == 49) {
                    player.closeInventory();
                } else if (slot == 50) {
                    plugin.saveConfig();
                    plugin.reloadConfig();
                    plugin.getSettings().load();
                    player.sendMessage(plugin.color("&a[SeedGuard] 配置已保存并重载。"));
                } else {
                    String group = groupAtSlot(slot);
                    if (group != null) openGroup(player, group);
                }
            }
            case "group" -> {
                int slot = event.getSlot();
                if (slot == 48) {
                    openAdmin(player);
                    return;
                }
                if (slot == 49) {
                    plugin.reloadConfig();
                    plugin.getSettings().load();
                    player.sendMessage(plugin.color("&a[SeedGuard] 配置已保存并重载。"));
                    openGroup(player, holder.group);
                    return;
                }
                GuiConfigOption o = optionAtSlot(holder.group, slot);
                if (o == null) return;
                if (o.type == GuiConfigOption.Type.BOOL) {
                    Object cur = plugin.getConfig().get(o.path);
                    boolean next = !(cur instanceof Boolean b && b);
                    plugin.getConfig().set(o.path, next);
                    plugin.saveConfig();
                    applyLive(o, next);
                    player.sendMessage(plugin.color("&a[SeedGuard] " + o.label + " 已设为 " + (next ? "开启" : "关闭")));
                    openGroup(player, holder.group);
                } else if (o.type == GuiConfigOption.Type.ENUM) {
                    List<String> opts = o.options;
                    if (opts == null || opts.isEmpty()) return;
                    Object raw = plugin.getConfig().get(o.path);
                    String cur = raw == null ? null : String.valueOf(raw);
                    int idx = cur == null ? -1 : opts.indexOf(cur);
                    // idx=-1 时从 0 开始；其余情况循环到下一项。加 opts.size() 防负数取模。
                    String next = opts.get((idx + 1 + opts.size()) % opts.size());
                    plugin.getConfig().set(o.path, next);
                    plugin.saveConfig();
                    Settings s = plugin.getSettings();
                    s.monitorAction = next;
                    player.sendMessage(plugin.color("&a[SeedGuard] " + o.label + " 已设为 " + next));
                    openGroup(player, holder.group);
                } else {
                    pendingEdits.put(player.getUniqueId(), new PendingEdit(o, holder.group));
                    player.closeInventory();
                    player.sendMessage(plugin.color("&e[SeedGuard] 请在聊天栏输入「" + o.label + "」的新值："));
                    if (o.type == GuiConfigOption.Type.LIST) {
                        player.sendMessage(plugin.color("&7多个值用英文逗号分隔，输入 cancel 取消。"));
                    } else {
                        player.sendMessage(plugin.color("&7输入 cancel 取消。"));
                    }
                }
            }
            case "structures" -> {
                if (event.getSlot() == 48) openAdmin(player);
            }
            default -> {
            }
        }
        } catch (Throwable t) {
            reportGuiError(player, "点击处理", t);
        }
    }

    /** Capture chat text for an in-progress GUI edit (async event). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingEdit edit = pendingEdits.get(player.getUniqueId());
        if (edit == null) return;
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        // Apply back on the player's own region thread; config/FS access is safe there.
        player.getScheduler().run(plugin, task -> {}, () -> {
            pendingEdits.remove(player.getUniqueId());
            if (text.equalsIgnoreCase("cancel")) {
                player.sendMessage(plugin.color("&a[SeedGuard] 已取消。"));
                openGroupOrAdmin(player, edit.group);
                return;
            }
            Object parsed = parse(edit.option, text);
            if (parsed == null) {
                player.sendMessage(plugin.color("&c[SeedGuard] 输入格式无效，未修改。"));
                openGroupOrAdmin(player, edit.group);
                return;
            }
            plugin.getConfig().set(edit.option.path, parsed);
            plugin.saveConfig();
            applyLive(edit.option, parsed);
            player.sendMessage(plugin.color("&a[SeedGuard] " + edit.option.label + " 已更新为: " + parsed));
            openGroupOrAdmin(player, edit.group);
        });
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        // Don't clear a pending edit when we ourselves closed the GUI for input.
        if (pendingEdits.containsKey(player.getUniqueId())) return;
        openMenus.remove(player.getUniqueId());
    }

    /** Cancel any in-flight GUI state for a quitting player (avoids stale lookups/maps). */
    public void forget(Player player) {
        UUID uuid = player.getUniqueId();
        pendingEdits.remove(uuid);
        openMenus.remove(uuid);
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private void openGroupOrAdmin(Player player, String group) {
        if (group == null) {
            // Only admins can reach GUI edit flows; fall back to the admin panel.
            if (player.hasPermission("seedguard.admin")) openAdmin(player);
        } else {
            openGroup(player, group);
        }
    }

    private Object parse(GuiConfigOption o, String text) {
        try {
            return switch (o.type) {
                case BOOL -> {
                    if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("on")) yield true;
                    if (text.equalsIgnoreCase("false") || text.equalsIgnoreCase("off")) yield false;
                    yield null;
                }
                case INT -> Integer.parseInt(text);
                case LONG -> Long.parseLong(text);
                case STRING -> text;
                case LIST -> List.of(text.split("\\s*,\\s*")).stream().filter(s -> !s.isEmpty()).toList();
                case ENUM -> o.options.contains(text) ? text : null;
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Apply a GUI change that needs more than a config write to take effect. */
    private void applyLive(GuiConfigOption o, Object value) {
        Settings s = plugin.getSettings();
        switch (o.path) {
            case "general.enabled" -> s.generalEnabled = (Boolean) value;
            case "general.debug" -> s.debug = (Boolean) value;
            case "structure-salts.enabled" -> {
                s.structureSaltsEnabled = (Boolean) value;
                if (Boolean.TRUE.equals(value) && plugin.getSaltProtector() != null) {
                    for (org.bukkit.World w : Bukkit.getWorlds()) {
                        if (s.enabledWorlds.contains(w.getName())) plugin.getSaltProtector().reapply(w);
                    }
                }
            }
            case "structure-salts.stronghold-rings" -> s.strongholdRings = (Boolean) value;
            case "structure-salts.log-each-salt" -> s.logEachSalt = (Boolean) value;
            case "fake-seed.enabled" -> s.fakeSeedEnabled = (Boolean) value;
            case "fake-seed.per-player" -> s.fakeSeedPerPlayer = (Boolean) value;
            case "fake-seed.rotation-interval-ticks" -> s.fakeSeedRotationTicks = (Long) value;
            case "fake-seed.log-rotations" -> s.logRotations = (Boolean) value;
            case "fake-seed.fallback-seed" -> s.fallbackSeed = (Long) value;
            case "command-firewall.enabled" -> s.firewallEnabled = (Boolean) value;
            case "command-firewall.blocked-commands" -> s.blockedCommands = (List<String>) value;
            case "command-firewall.block-execute-wrappers" -> s.blockExecuteWrappers = (Boolean) value;
            case "command-firewall.blocked-substrings" -> s.blockedSubstrings = (List<String>) value;
            case "command-firewall.tab-complete-filter" -> s.tabCompleteFilter = (Boolean) value;
            case "command-firewall.bypass-permission" -> s.bypassPermission = (String) value;
            case "command-firewall.deny-message" -> s.denyMessage = (String) value;
            case "command-firewall.kick-after-attempts" -> s.kickAfterAttempts = (Integer) value;
            case "command-firewall.kick-window-seconds" -> s.kickWindowSeconds = (Integer) value;
            case "locate-decoy.enabled" -> s.locateDecoyEnabled = (Boolean) value;
            case "locate-decoy.decoy-radius" -> s.decoyRadius = (Integer) value;
            case "end-fingerprint.enabled" -> s.endFingerprintEnabled = (Boolean) value;
            case "end-fingerprint.end-spike-heights" -> s.endSpikeHeights = (Boolean) value;
            case "end-fingerprint.end-city-glass" -> s.endCityGlass = (Boolean) value;
            case "end-fingerprint.ender-eye-jitter" -> s.enderEyeJitterEnabled = (Boolean) value;
            case "end-fingerprint.ender-eye-jitter-blocks" -> s.enderEyeJitterBlocks = (Integer) value;
            case "treasure-map.enabled" -> s.treasureMapEnabled = (Boolean) value;
            case "slime-chunk.enabled" -> s.slimeChunkEnabled = (Boolean) value;
            case "monitor.enabled" -> s.monitorEnabled = (Boolean) value;
            case "monitor.suspicion-threshold" -> s.suspicionThreshold = (Integer) value;
            case "monitor.window-seconds" -> s.windowSeconds = (Integer) value;
            case "monitor.log-file" -> s.logFile = (String) value;
            case "monitor.log-blocked-commands" -> s.logBlockedCommands = (Boolean) value;
            case "seed-integrity.enabled" -> s.seedIntegrityEnabled = (Boolean) value;
            case "seed-integrity.check-interval-ticks" -> s.seedIntegrityCheckTicks = (Integer) value;
            case "gui.player-fake-seed" -> s.guiPlayerFakeSeed = (Boolean) value;
            case "gui.fake-seed-message" -> s.guiFakeSeedMessage = (String) value;
            case "crypto.enabled-worlds" -> s.enabledWorlds = (List<String>) value;
            case "crypto.secret-key" -> s.secretKey = (String) value;
            default -> {
            }
        }
    }

    private String groupAtSlot(int slot) {
        List<String> groups = List.copyOf(GuiConfigOption.groups().keySet());
        int[] slots = {18, 19, 20, 21, 22, 23, 27, 28, 29, 30, 31, 32};
        for (int i = 0; i < slots.length && i < groups.size(); i++) {
            if (slots[i] == slot) return groups.get(i);
        }
        return null;
    }

    private GuiConfigOption optionAtSlot(String group, int slot) {
        List<GuiConfigOption> opts = GuiConfigOption.ofGroup(group);
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
        for (int i = 0; i < slots.length && i < opts.size(); i++) {
            if (slots[i] == slot) return opts.get(i);
        }
        return null;
    }

    private String nameOf(String group) {
        return GuiConfigOption.groups().getOrDefault(group, group);
    }

    private ItemStack pane() {
        ItemStack item = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(" "));
        item.setItemMeta(meta);
        return item;
    }

    /** 把 & 色码字符串正确解析为 Adventure Component（Component.text() 不解析 § 色码）。 */
    private static Component component(String legacy) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(legacy == null ? "" : legacy);
    }

    private ItemStack button(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        // name/lore 使用 § 色码；Component.text(§...) 会把 § 当普通字符显示成乱码，
        // legacySection() 才能把 §x 正确转成颜色/格式。
        meta.displayName(LegacyComponentSerializer.legacySection().deserialize(name == null ? "" : name));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String l : lore) lines.add(LegacyComponentSerializer.legacySection().deserialize(l == null ? "" : l));
            meta.lore(lines);
        }
        item.setItemMeta(meta);
        return item;
    }

    private static final class PendingEdit {
        final GuiConfigOption option;
        final String group;

        PendingEdit(GuiConfigOption option, String group) {
            this.option = option;
            this.group = group;
        }
    }

    private static final class GuiHolder implements InventoryHolder {
        final String menu;
        final String group;
        Inventory inventory;

        GuiHolder(String menu, String group) {
            this.menu = menu;
            this.group = group;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
