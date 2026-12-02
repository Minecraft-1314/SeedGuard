package com.seedguard.gui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Metadata for every editable configuration option shown in the Chinese GUI.
 * Each option maps 1:1 to a config.yml path and knows how it should be edited.
 */
public final class GuiConfigOption {

    public enum Type {
        BOOL,   // click to toggle true/false
        INT,    // click -> chat input, plain integer
        LONG,   // click -> chat input, long integer
        STRING, // click -> chat input, text
        LIST,   // click -> chat input, comma-separated list
        ENUM    // click to cycle through predefined values
    }

    public final String path;
    public final String label;   // Chinese display name
    public final String group;   // config path prefix / category key
    public final Type type;
    public final String lore;    // Chinese hint
    public final List<String> options; // ENUM candidates

    public GuiConfigOption(String path, String label, String group, Type type, String lore, String... options) {
        this.path = path;
        this.label = label;
        this.group = group;
        this.type = type;
        this.lore = lore;
        this.options = List.of(options);
    }

    private static final List<GuiConfigOption> ALL = new ArrayList<>();

    private static void add(GuiConfigOption o) {
        ALL.add(o);
    }

    static {
        // ── 总览 ──────────────────────────────────────────────
        add(new GuiConfigOption("general.enabled", "总开关", "general", Type.BOOL,
                "关闭后所有保护模块停止工作"));
        add(new GuiConfigOption("general.debug", "调试日志", "general", Type.BOOL,
                "输出反射/封包诊断，排障用"));

        // ── 密钥与世界 ────────────────────────────────────────
        add(new GuiConfigOption("crypto.secret-key", "密钥", "crypto", Type.STRING,
                "256 位密钥，泄露后盐可被重算；修改需重启"));
        add(new GuiConfigOption("crypto.enabled-worlds", "启用世界列表", "crypto", Type.LIST,
                "逗号分隔，例如 world,world_nether"));

        // ── 结构盐加密 ────────────────────────────────────────
        add(new GuiConfigOption("structure-salts.enabled", "结构盐加密（核心）", "structure-salts", Type.BOOL,
                "把真实结构搬到与种子脱钩的坐标"));
        add(new GuiConfigOption("structure-salts.log-each-salt", "记录每个盐", "structure-salts", Type.BOOL,
                "调试用，输出每个结构集的新盐"));
        add(new GuiConfigOption("structure-salts.stronghold-rings", "要塞环重算", "structure-salts", Type.BOOL,
                "让末影之眼指向搬迁后的安全要塞"));

        // ── 假种子 ────────────────────────────────────────────
        add(new GuiConfigOption("fake-seed.enabled", "假种子", "fake-seed", Type.BOOL,
                "改写客户端 JOIN_GAME/RESPAWN 的 hashedSeed"));
        add(new GuiConfigOption("fake-seed.per-player", "每玩家独立", "fake-seed", Type.BOOL,
                "强烈建议开启，避免玩家间交叉比对"));
        add(new GuiConfigOption("fake-seed.rotation-interval-ticks", "轮换间隔(tick)", "fake-seed", Type.INT,
                "1200=60 秒；0=不轮换"));
        add(new GuiConfigOption("fake-seed.log-rotations", "记录轮换", "fake-seed", Type.BOOL,
                "输出假种子轮换日志"));
        add(new GuiConfigOption("fake-seed.fallback-seed", "固定假种子", "fake-seed", Type.LONG,
                "每玩家独立关闭时使用的种子；0=随机"));

        // ── 命令防火墙 ────────────────────────────────────────
        add(new GuiConfigOption("command-firewall.enabled", "命令防火墙", "command-firewall", Type.BOOL,
                "Netty 层拦截泄密命令"));
        add(new GuiConfigOption("command-firewall.blocked-commands", "封禁命令列表", "command-firewall", Type.LIST,
                "逗号分隔，不带前导斜杠，如 seed,seedguard:seed"));
        add(new GuiConfigOption("command-firewall.block-execute-wrappers", "拦截 execute 包装", "command-firewall", Type.BOOL,
                "递归解析 /execute ... run seed 链"));
        add(new GuiConfigOption("command-firewall.blocked-substrings", "封禁子串列表", "command-firewall", Type.LIST,
                "逗号分隔，命中子串即拦截"));
        add(new GuiConfigOption("command-firewall.tab-complete-filter", "Tab 补全过滤", "command-firewall", Type.BOOL,
                "从补全列表剔除被封命令"));
        add(new GuiConfigOption("command-firewall.bypass-permission", "绕过权限节点", "command-firewall", Type.STRING,
                "拥有此权限者完全绕过防火墙"));
        add(new GuiConfigOption("command-firewall.deny-message", "拒绝提示", "command-firewall", Type.STRING,
                "支持 & 色码"));
        add(new GuiConfigOption("command-firewall.kick-after-attempts", "踢出阈值", "command-firewall", Type.INT,
                "窗口内达到此次数则踢出；0=不踢"));
        add(new GuiConfigOption("command-firewall.kick-window-seconds", "踢出窗口(秒)", "command-firewall", Type.INT,
                "踢出计数的时间窗口"));

        // ── 定位欺骗 ──────────────────────────────────────────
        add(new GuiConfigOption("locate-decoy.enabled", "/locate 欺骗", "locate-decoy", Type.BOOL,
                "结构盐开启时建议关闭，见说明"));
        add(new GuiConfigOption("locate-decoy.decoy-radius", "欺骗半径", "locate-decoy", Type.INT,
                "假坐标相对玩家的半径"));

        // ── 末地指纹 ──────────────────────────────────────────
        add(new GuiConfigOption("end-fingerprint.enabled", "末地指纹随机化", "end-fingerprint", Type.BOOL,
                "打乱末地可反推种子的视觉特征"));
        add(new GuiConfigOption("end-fingerprint.end-spike-heights", "末地柱高度", "end-fingerprint", Type.BOOL,
                "随机加高黑曜石柱帽"));
        add(new GuiConfigOption("end-fingerprint.end-city-glass", "末地城玻璃", "end-fingerprint", Type.BOOL,
                "紫红玻璃换成随机羊毛"));
        add(new GuiConfigOption("end-fingerprint.ender-eye-jitter", "末影之眼抖动", "end-fingerprint", Type.BOOL,
                "微调末影之眼落点防三角定位"));
        add(new GuiConfigOption("end-fingerprint.ender-eye-jitter-blocks", "抖动半径(格)", "end-fingerprint", Type.INT,
                "保持较小以免影响寻路"));

        // ── 藏宝图 / 史莱姆 ───────────────────────────────────
        add(new GuiConfigOption("treasure-map.enabled", "藏宝图欺骗", "treasure-map", Type.BOOL,
                "结构盐开启时建议关闭"));
        add(new GuiConfigOption("slime-chunk.enabled", "史莱姆区块", "slime-chunk", Type.BOOL,
                "通常冗余，按需开启"));

        // ── 行为监控 ──────────────────────────────────────────
        add(new GuiConfigOption("monitor.enabled", "行为监控", "monitor", Type.BOOL,
                "统计可疑行为并处置"));
        add(new GuiConfigOption("monitor.suspicion-threshold", "可疑阈值", "monitor", Type.INT,
                "窗口内达到此值视为可疑"));
        add(new GuiConfigOption("monitor.window-seconds", "统计窗口(秒)", "monitor", Type.INT,
                "滚动统计窗口"));
        add(new GuiConfigOption("monitor.action", "处置动作", "monitor", Type.ENUM,
                "点击循环切换", "LOG", "WARN", "KICK", "BAN"));
        add(new GuiConfigOption("monitor.log-file", "审计日志", "monitor", Type.STRING,
                "相对插件数据目录"));
        add(new GuiConfigOption("monitor.log-blocked-commands", "记录封禁命令", "monitor", Type.BOOL,
                "记录玩家、命令与时间"));

        // ── 种子看门狗 ────────────────────────────────────────
        add(new GuiConfigOption("seed-integrity.enabled", "种子完整性看门狗", "seed-integrity", Type.BOOL,
                "检测并回滚运行时改种"));
        add(new GuiConfigOption("seed-integrity.check-interval-ticks", "检查间隔(tick)", "seed-integrity", Type.INT,
                "200=10 秒"));

        // ── 界面与展示 ────────────────────────────────────────
        add(new GuiConfigOption("gui.player-fake-seed", "玩家显示假种子", "gui", Type.BOOL,
                "开启后玩家输入 /seed 看到假种子而非被封禁"));
        add(new GuiConfigOption("gui.fake-seed-message", "假种子提示", "gui", Type.STRING,
                "用 %seed% 代表假种子，支持 & 色码"));
    }

    public static List<GuiConfigOption> all() {
        return List.copyOf(ALL);
    }

    public static List<GuiConfigOption> ofGroup(String group) {
        return ALL.stream().filter(o -> o.group.equals(group)).toList();
    }

    /** Ordered category key -> Chinese category name. */
    public static Map<String, String> groups() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("general", "总览");
        m.put("crypto", "密钥与世界");
        m.put("structure-salts", "结构盐加密");
        m.put("fake-seed", "假种子");
        m.put("command-firewall", "命令防火墙");
        m.put("locate-decoy", "定位欺骗");
        m.put("end-fingerprint", "末地指纹");
        m.put("treasure-map", "藏宝图");
        m.put("slime-chunk", "史莱姆区块");
        m.put("monitor", "行为监控");
        m.put("seed-integrity", "种子看门狗");
        m.put("gui", "界面与展示");
        return m;
    }
}
