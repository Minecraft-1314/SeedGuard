package com.seedguard;

import com.github.retrooper.packetevents.PacketEvents;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.seedguard.command.SeedCommandFirewall;
import com.seedguard.command.TabCompleteFilter;
import com.seedguard.config.Settings;
import com.seedguard.crypto.CryptoUtil;
import com.seedguard.gui.SeedGuiManager;
import com.seedguard.locate.LocateDecoy;
import com.seedguard.monitor.BehaviourMonitor;
import com.seedguard.network.FakeSeedManager;
import com.seedguard.network.PacketProtectionListener;
import com.seedguard.structure.StructureSaltProtector;
import com.seedguard.util.AuditLog;
import com.seedguard.world.EnderEyeJitter;
import com.seedguard.world.EndFingerprint;
import com.seedguard.world.SeedIntegrityWatchdog;
import com.seedguard.world.TreasureMapSpoofer;
import org.bukkit.ChatColor;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SeedGuard-Folia - anti seed-cracking suite for Folia 26.3 (Java 25).
 *
 * Modules:
 *  - structure salt encryption (SHA-256, secret-keyed)
 *  - JOIN_GAME / RESPAWN hashedSeed rewriting via PacketEvents
 *  - /seed and /execute wrapper firewall at the Netty layer
 *  - /locate decoys, End fingerprint randomisation, treasure-map spoofing
 *  - behaviour monitoring + append-only audit log
 *
 * Note: no plugin can make a world absolutely uncrackable - a player can always
 * derive the seed from positions they legitimately observe. This suite raises
 * the cost by removing every server-controlled shortcut.
 */
public final class SeedGuardPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private Settings settings;
    private AuditLog audit;
    private BehaviourMonitor monitor;
    private FakeSeedManager fakeSeeds;
    private StructureSaltProtector saltProtector;
    private SeedCommandFirewall firewall;
    private SeedIntegrityWatchdog watchdog;
    private SeedGuiManager guiManager;

    private boolean packetEventsReady = false;

    /** Cached once during startup so network threads never walk the world list. */
    private volatile long cachedServerSeed;

    /** Task handles kept so they can be cancelled (and restarted) on toggle/disable. */
    private ScheduledTask watchdogTask;
    private ScheduledTask rotationTask;

    /** Per-module health, exposed through /seedguard status. */
    private final Map<String, String> moduleStatus = new ConcurrentHashMap<>();

    @Override
    public void onLoad() {
        // Initialise PacketEvents early (shaded + relocated into this plugin).
        try {
            PacketEventsSettings peSettings = new PacketEventsSettings()
                    .checkForUpdates(false)
                    .bStats(false)
                    .reEncodeByDefault(true);
            PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this, peSettings));
            PacketEvents.getAPI().load();
            packetEventsReady = true;
        } catch (Throwable t) {
            getLogger().severe("Failed to load PacketEvents: " + t.getMessage());
            moduleStatus.put("PacketEvents", "DISABLED:" + safeReason(t));
        }
    }

    @Override
    public void onEnable() {
        settings = new Settings(this);
        settings.load();

        // Cache the world seed BEFORE constructing FakeSeedManager (which runs on enable).
        try {
            long seed = 0L;
            for (World world : getServer().getWorlds()) {
                if (world != null && world.getEnvironment() == World.Environment.NORMAL) {
                    seed = world.getSeed();
                    break;
                }
            }
            cachedServerSeed = seed;
        } catch (Throwable t) {
            cachedServerSeed = 0L;
            getLogger().severe("Failed to cache world seed: " + safeReason(t));
        }

        try {
            audit = new AuditLog(this);
            audit.init(settings.logFile);
            moduleStatus.put("AuditLog", "OK");
        } catch (Throwable t) {
            moduleStatus.put("AuditLog", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to initialise audit log: " + safeReason(t));
            audit = null;
        }
        try {
            monitor = new BehaviourMonitor(this, audit);
            moduleStatus.put("BehaviourMonitor", "OK");
        } catch (Throwable t) {
            moduleStatus.put("BehaviourMonitor", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to initialise behaviour monitor: " + safeReason(t));
        }

        registerListener("Core", this);
        registerListener("WorldListener", new WorldListener());
        registerListener("PlayerCleanup", new PlayerCleanup());

        // Chinese-language GUI (admin config + player fake-seed view).
        try {
            guiManager = new SeedGuiManager(this);
            getServer().getPluginManager().registerEvents(guiManager, this);
            moduleStatus.put("GUI", "OK");
        } catch (Throwable t) {
            moduleStatus.put("GUI", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to initialise GUI: " + safeReason(t));
            guiManager = null;
        }

        // Listeners are registered unconditionally; each listener checks its own
        // feature flag internally so hot-toggling never requires re-registration.
        registerListener("LocateDecoy", new LocateDecoy(this));
        try {
            getServer().getPluginManager().registerEvents(new EndFingerprint(this, settings.secretKey), this);
            moduleStatus.put("EndFingerprint", "OK");
        } catch (Throwable t) {
            moduleStatus.put("EndFingerprint", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to register EndFingerprint: " + safeReason(t));
        }
        try {
            getServer().getPluginManager().registerEvents(new EnderEyeJitter(this, settings.secretKey), this);
            moduleStatus.put("EnderEyeJitter", "OK");
        } catch (Throwable t) {
            moduleStatus.put("EnderEyeJitter", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to register EnderEyeJitter: " + safeReason(t));
        }

        // Structure salt protector (applied on WorldInitEvent).
        try {
            saltProtector = new StructureSaltProtector(this, settings.secretKey,
                    settings.logEachSalt, settings.strongholdRings);
            moduleStatus.put("StructureSalts", "OK");
        } catch (Throwable t) {
            moduleStatus.put("StructureSalts", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to initialise structure salt protector: " + safeReason(t));
            saltProtector = null;
        }

        // Seed integrity watchdog. Task is always started; the task body checks flags.
        try {
            watchdog = new SeedIntegrityWatchdog(this);
            for (World world : getServer().getWorlds()) {
                watchdog.pin(world);
            }
            moduleStatus.put("Watchdog", "OK");
        } catch (Throwable t) {
            moduleStatus.put("Watchdog", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to initialise seed integrity watchdog: " + safeReason(t));
            watchdog = null;
        }
        startWatchdog();

        // Command /seedguard.
        try {
            if (getCommand("seedguard") != null) {
                getCommand("seedguard").setExecutor(this);
                getCommand("seedguard").setTabCompleter(this);
                moduleStatus.put("Command", "OK");
            } else {
                moduleStatus.put("Command", "DISABLED:command not registered in plugin.yml");
            }
        } catch (Throwable t) {
            moduleStatus.put("Command", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to register command: " + safeReason(t));
        }

        // Network-layer modules.
        if (packetEventsReady) {
            try {
                PacketEvents.getAPI().init();

                fakeSeeds = new FakeSeedManager(this, settings.secretKey, cachedServerSeed,
                        settings.fakeSeedPerPlayer, settings.fallbackSeed);
                moduleStatus.put("FakeSeed", "OK");

                PacketEvents.getAPI().getEventManager().registerListener(
                        new PacketProtectionListener(this, fakeSeeds));
                moduleStatus.put("PacketProtection", "OK");

                firewall = new SeedCommandFirewall(this, audit);
                PacketEvents.getAPI().getEventManager().registerListener(firewall);
                moduleStatus.put("Firewall", "OK");

                PacketEvents.getAPI().getEventManager().registerListener(new TabCompleteFilter(this));
                moduleStatus.put("TabCompleteFilter", "OK");

                PacketEvents.getAPI().getEventManager().registerListener(
                        new TreasureMapSpoofer(this, settings.secretKey));
                moduleStatus.put("TreasureMapSpoofer", "OK");

                startSeedRotation();
            } catch (Throwable t) {
                moduleStatus.put("PacketEvents", "DISABLED:" + safeReason(t));
                getLogger().severe("Failed to initialise PacketEvents listeners: " + safeReason(t));
                packetEventsReady = false;
            }
        } else {
            getLogger().warning("PacketEvents unavailable - network-layer protections will NOT run.");
        }

        getLogger().info("SeedGuard-Folia enabled. World seed hidden from network packets; "
                + "structure salts encrypted for worlds: " + settings.enabledWorlds);
        if (!settings.generalEnabled) {
            getLogger().warning("general.enabled is false - protection modules are effectively disabled.");
        }
    }

    /** Register one Bukkit listener, isolating failures so other modules still load. */
    private void registerListener(String name, Listener listener) {
        try {
            getServer().getPluginManager().registerEvents(listener, this);
            moduleStatus.put(name, "OK");
        } catch (Throwable t) {
            moduleStatus.put(name, "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to register listener " + name + ": " + safeReason(t));
        }
    }

    @Override
    public void onDisable() {
        try {
            if (watchdogTask != null) {
                watchdogTask.cancel();
                watchdogTask = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (rotationTask != null) {
                rotationTask.cancel();
                rotationTask = null;
            }
        } catch (Throwable ignored) {
        }
        if (packetEventsReady) {
            try {
                PacketEvents.getAPI().terminate();
            } catch (Throwable ignored) {
            }
        }
        getLogger().info("SeedGuard-Folia disabled.");
    }

    /** Start the periodic seed-integrity check using Folia's global scheduler. */
    private void startWatchdog() {
        if (watchdog == null || settings.seedIntegrityCheckTicks <= 0) return;
        if (watchdogTask != null) {
            try { watchdogTask.cancel(); } catch (Throwable ignored) { }
            watchdogTask = null;
        }
        try {
            watchdogTask = getServer().getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                if (!settings.generalEnabled || !settings.seedIntegrityEnabled) return;
                if (watchdog == null) return;
                try {
                    watchdog.checkAll();
                } catch (Throwable t) {
                    getLogger().severe("[Watchdog] check failed: " + safeReason(t));
                }
            }, settings.seedIntegrityCheckTicks, settings.seedIntegrityCheckTicks);
            moduleStatus.put("Watchdog", "OK");
        } catch (Throwable t) {
            moduleStatus.put("Watchdog", "DISABLED:" + safeReason(t));
            getLogger().severe("Failed to start watchdog task: " + safeReason(t));
        }
    }

    /** Start the periodic fake-seed rotation using Folia's global scheduler. */
    private void startSeedRotation() {
        if (settings.fakeSeedRotationTicks <= 0) return;
        if (rotationTask != null) {
            try { rotationTask.cancel(); } catch (Throwable ignored) { }
            rotationTask = null;
        }
        try {
            rotationTask = getServer().getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                if (!settings.generalEnabled || !settings.fakeSeedEnabled || fakeSeeds == null) return;
                for (Player player : getServer().getOnlinePlayers()) {
                    UUID uuid = player.getUniqueId();
                    long fresh = fakeSeeds.rotate(uuid);
                    if (settings.logRotations) {
                        getLogger().fine("[FAKE-SEED] rotated " + player.getName() + " -> " + fresh);
                    }
                }
            }, settings.fakeSeedRotationTicks, settings.fakeSeedRotationTicks);
        } catch (Throwable t) {
            getLogger().severe("Failed to start seed rotation task: " + safeReason(t));
        }
    }

    /** Apply structure salt encryption on world initialisation. */
    private final class WorldListener implements Listener {
        @EventHandler(priority = EventPriority.LOWEST)
        public void onWorldInit(WorldInitEvent event) {
            if (!settings.generalEnabled || !settings.structureSaltsEnabled) return;
            World world = event.getWorld();
            if (!settings.enabledWorlds.contains(world.getName())) return;
            if (saltProtector != null) {
                try {
                    saltProtector.apply(world);
                } catch (Throwable t) {
                    getLogger().severe("[StructureSalts] apply failed for " + world.getName() + ": " + safeReason(t));
                }
            }
            if (settings.seedIntegrityEnabled && watchdog != null) {
                try {
                    watchdog.pin(world);
                } catch (Throwable t) {
                    getLogger().severe("[Watchdog] pin failed for " + world.getName() + ": " + safeReason(t));
                }
            }
        }

        @EventHandler
        public void onWorldUnload(WorldUnloadEvent event) {
            if (watchdog == null) return;
            try {
                watchdog.forget(event.getWorld().getName());
            } catch (Throwable t) {
                getLogger().warning("[Watchdog] forget failed on unload: " + safeReason(t));
            }
        }
    }

    private final class PlayerCleanup implements Listener {
        @EventHandler
        public void onQuit(PlayerQuitEvent event) {
            UUID uuid = event.getPlayer().getUniqueId();
            if (fakeSeeds != null) fakeSeeds.forget(uuid);
            // The command/net agent provides forget(UUID) on SeedCommandFirewall.
            // If that build is not present yet, the compile-time failure here is
            // the signal to add it; runtime-wise the call itself is harmless.
            if (firewall != null) firewall.forget(uuid);
            if (monitor != null) monitor.forget(uuid);
            if (guiManager != null) guiManager.forget(event.getPlayer());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "reload" -> {
                try {
                    settings.load();
                    // World folders can appear at runtime; refresh the cached seed too.
                    long seed = 0L;
                    for (World world : getServer().getWorlds()) {
                        if (world != null && world.getEnvironment() == World.Environment.NORMAL) {
                            seed = world.getSeed();
                            break;
                        }
                    }
                    cachedServerSeed = seed;
                    sender.sendMessage(color("&a[SeedGuard] 配置已重新加载。"));
                } catch (Throwable t) {
                    getLogger().severe("Reload failed: " + safeReason(t));
                    sender.sendMessage(color("&c[SeedGuard] 配置重载失败: " + safeReason(t)));
                }
            }
            case "status" -> {
                sender.sendMessage(color("&6[SeedGuard] 状态:"));
                sender.sendMessage(color("  &7启用: &f" + settings.generalEnabled));
                sender.sendMessage(color("  &7结构盐加密: &f" + settings.structureSaltsEnabled));
                sender.sendMessage(color("  &7假种子: &f" + (settings.fakeSeedEnabled && packetEventsReady)));
                sender.sendMessage(color("  &7命令拦截: &f" + (settings.firewallEnabled && packetEventsReady)));
                sender.sendMessage(color("  &7/locate 欺骗: &f" + settings.locateDecoyEnabled));
                sender.sendMessage(color("  &7末地指纹: &f" + settings.endFingerprintEnabled));
                sender.sendMessage(color("  &7末影之眼抖动: &f" + settings.enderEyeJitterEnabled));
                sender.sendMessage(color("  &7Tab补全过滤: &f" + (settings.tabCompleteFilter && packetEventsReady)));
                sender.sendMessage(color("  &7种子完整性看门狗: &f" + settings.seedIntegrityEnabled));
                sender.sendMessage(color("  &7行为监控: &f" + settings.monitorEnabled));
                sender.sendMessage(color("  &7PacketEvents: &f" + packetEventsReady));
                sender.sendMessage(color("  &7缓存种子: &f" + cachedServerSeed));
                sender.sendMessage(color("  &8── 模块状态 ──"));
                for (Map.Entry<String, String> entry : moduleStatus.entrySet()) {
                    String value = entry.getValue();
                    String styled = value.startsWith("OK") ? "&a" + value : "&c" + value;
                    sender.sendMessage(color("  &7" + entry.getKey() + ": &f" + styled));
                }
            }
            case "secret" -> {
                if (!sender.hasPermission("seedguard.admin")) {
                    sender.sendMessage(color("&c无权限。"));
                    return true;
                }
                sender.sendMessage(color("&6[SeedGuard] 密钥: &f" + settings.secretKey));
                sender.sendMessage(color("&c请勿泄露此密钥或将其提交到公开仓库！"));
            }
            case "rotate" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(color("&c该命令只能由玩家执行。"));
                    return true;
                }
                if (fakeSeeds != null) {
                    long fresh = fakeSeeds.rotate(player.getUniqueId());
                    player.sendMessage(color("&a[SeedGuard] 你的假种子已轮换: " + fresh));
                } else {
                    player.sendMessage(color("&c假种子模块不可用。"));
                }
            }
            case "toggle" -> {
                if (!sender.hasPermission("seedguard.admin")) {
                    sender.sendMessage(color("&c无权限。"));
                    return true;
                }
                handleToggle(sender, args);
            }
            case "gui" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage(color("&c该命令只能由玩家执行。"));
                    return true;
                }
                if (player.hasPermission("seedguard.admin")) {
                    if (guiManager != null) {
                        guiManager.openAdmin(player);
                    } else {
                        player.sendMessage(color("&cGUI 模块不可用。"));
                    }
                } else {
                    // 普通玩家没有 GUI；仅显示其假种子文字提示。
                    showFakeSeed(player);
                }
            }
            default -> sendHelp(sender);
        }
        return true;
    }

    /**
     * Hot-toggle a protection module without a full restart. Some modules can
     * be switched purely by flipping the in-memory flag (they check it on every
     * packet/event); others need a one-off re-scan of already-loaded worlds or
     * the state of their scheduler task.
     */
    private void handleToggle(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(color("&e用法: /seedguard toggle <模块> <on|off>"));
            sender.sendMessage(color("&7模块: salt | firewall | tab | monitor | watchdog | eye | fake | locate | treasure | all"));
            return;
        }
        String module = args[1].toLowerCase();
        boolean on;
        if (args[2].equalsIgnoreCase("on")) on = true;
        else if (args[2].equalsIgnoreCase("off")) on = false;
        else {
            sender.sendMessage(color("&c状态必须是 on 或 off。"));
            return;
        }

        String msg;
        switch (module) {
            case "salt" -> {
                settings.structureSaltsEnabled = on;
                getConfig().set("structure-salts.enabled", on);
                saveConfig();
                if (on && saltProtector != null) {
                    for (World w : getServer().getWorlds()) {
                        if (settings.enabledWorlds.contains(w.getName())) saltProtector.reapply(w);
                    }
                }
                msg = "结构盐加密";
            }
            case "firewall" -> {
                settings.firewallEnabled = on;
                getConfig().set("command-firewall.enabled", on);
                saveConfig();
                msg = "命令防火墙";
            }
            case "tab" -> {
                settings.tabCompleteFilter = on;
                getConfig().set("command-firewall.tab-complete-filter", on);
                saveConfig();
                msg = "Tab补全过滤";
            }
            case "monitor" -> {
                settings.monitorEnabled = on;
                getConfig().set("monitor.enabled", on);
                saveConfig();
                msg = "行为监控";
            }
            case "watchdog" -> {
                settings.seedIntegrityEnabled = on;
                getConfig().set("seed-integrity.enabled", on);
                saveConfig();
                if (on) {
                    if (watchdog == null) {
                        try {
                            watchdog = new SeedIntegrityWatchdog(this);
                            for (World w : getServer().getWorlds()) watchdog.pin(w);
                            moduleStatus.put("Watchdog", "OK");
                        } catch (Throwable t) {
                            watchdog = null;
                            moduleStatus.put("Watchdog", "DISABLED:" + safeReason(t));
                            getLogger().severe("Failed to restart watchdog: " + safeReason(t));
                        }
                    } else {
                        for (World w : getServer().getWorlds()) watchdog.pin(w);
                    }
                    startWatchdog(); // 幂等：若任务仍在，先取消再重新调度。
                } else if (watchdogTask != null) {
                    try { watchdogTask.cancel(); } catch (Throwable ignored) { }
                    watchdogTask = null;
                }
                msg = "种子完整性看门狗";
            }
            case "eye" -> {
                settings.enderEyeJitterEnabled = on;
                getConfig().set("end-fingerprint.ender-eye-jitter", on);
                saveConfig();
                msg = "末影之眼抖动";
            }
            case "fake" -> {
                settings.fakeSeedEnabled = on;
                getConfig().set("fake-seed.enabled", on);
                saveConfig();
                if (on) startSeedRotation(); // 幂等重启，确保关闭期间轮换停止后能恢复。
                else if (rotationTask != null) {
                    try { rotationTask.cancel(); } catch (Throwable ignored) { }
                    rotationTask = null;
                }
                msg = "假种子";
            }
            case "locate" -> {
                settings.locateDecoyEnabled = on;
                getConfig().set("locate-decoy.enabled", on);
                saveConfig();
                msg = "/locate 欺骗";
            }
            case "treasure" -> {
                settings.treasureMapEnabled = on;
                getConfig().set("treasure-map.enabled", on);
                saveConfig();
                msg = "藏宝图欺骗";
            }
            case "all" -> {
                settings.generalEnabled = on;
                getConfig().set("general.enabled", on);
                saveConfig();
                msg = "全部保护模块";
            }
            default -> {
                sender.sendMessage(color("&c未知模块: " + module));
                return;
            }
        }
        sender.sendMessage(color("&a[SeedGuard] " + msg + " 已" + (on ? "开启" : "关闭") + "（配置已持久化）。"));
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(color("&6=== SeedGuard-Folia ==="));
        sender.sendMessage(color("&e/seedguard gui  &7- 打开中文配置面板（管理员）"));
        sender.sendMessage(color("&e/seedguard status  &7- 查看状态"));
        sender.sendMessage(color("&e/seedguard reload  &7- 重新加载配置"));
        sender.sendMessage(color("&e/seedguard toggle <模块> <on|off>  &7- 热切换模块（管理员）"));
        sender.sendMessage(color("&e/seedguard secret  &7- 查看密钥（管理员）"));
        sender.sendMessage(color("&e/seedguard rotate  &7- 轮换你的假种子"));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("gui", "status", "reload", "secret", "rotate", "toggle").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("toggle")) {
            return List.of("salt", "firewall", "tab", "monitor", "watchdog", "eye", "fake", "locate", "treasure", "all").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase())).toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("toggle")) {
            return List.of("on", "off").stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase())).toList();
        }
        return List.of();
    }

    // ─── Shared helpers ───────────────────────────────────────────────────────────

    public String color(String text) {
        return text == null ? "" : ChatColor.translateAlternateColorCodes('&', text);
    }

    public long getServerSeed() {
        return cachedServerSeed;
    }

    /** Never let an exception message leak or crash the enable path. */
    private String safeReason(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }

    public Settings getSettings() {
        return settings;
    }

    public BehaviourMonitor getMonitor() {
        return monitor;
    }

    public AuditLog getAudit() {
        return audit;
    }

    public FakeSeedManager getFakeSeed() {
        return fakeSeeds;
    }

    public StructureSaltProtector getSaltProtector() {
        return saltProtector;
    }

    /** Show a normal player the configured (fake) seed message for /seed. */
    public void showFakeSeed(Player player) {
        // Called from Netty threads by the firewall: hop onto the entity thread.
        player.getScheduler().run(this, task -> {}, () -> {
            if (fakeSeeds == null) {
                player.sendMessage(color("&c[SeedGuard] 假种子模块不可用。"));
                return;
            }
            long fake = fakeSeeds.getSeed(player.getUniqueId());
            String template = settings.guiFakeSeedMessage != null
                    ? settings.guiFakeSeedMessage : "&a客户端世界种子: &f%seed%";
            player.sendMessage(color(template.replace("%seed%", String.valueOf(fake))));
        });
    }
}
