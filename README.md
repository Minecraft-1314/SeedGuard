# SeedGuard-Folia

面向 **Folia 26.3（Minecraft 26.3 / Java 25）** 的全自研防种子破解插件。

## 功能

| 模块 | 原理 | 防护目标 |
|---|---|---|
| 结构盐加密 | 用密钥派生的 SHA-256 salt 替换每个 StructureSet 的 `int salt`，并重算要塞同心环种子 | SeedCrackerX / chunkbase 的结构坐标反推 |
| 假 hashedSeed | 在 Netty 层改写 `JOIN_GAME` / `RESPAWN` 的 `hashedSeed` 为每玩家独立、定期轮换的假种子 | 客户端生物群系 / 结构 / 史莱姆区块计算 |
| 命令防火墙 | Netty 层递归解析 `/execute ... run ...` 链（深度上限 64），支持引号分词与命名空间归一化，拦截 `/seed` 及其所有包装 | `/seed` 直接泄露与 `/execute` 嵌套绕过 |
| Tab 补全过滤 | 在 `TAB_COMPLETE` 包到达客户端前剔除被封命令/别名，让 `/seed` 等从候选列表里消失 | 通过 Tab 补全发现可用命令 |
| /locate 欺骗（默认关） | `StructuresLocateEvent` 返回假坐标；salt 路线下无需开启，见下文 | `/locate` 精确结构坐标 |
| 末地指纹随机化 | 末地黑曜石柱帽高随机加高、末地城紫红玻璃替换为随机羊毛 | 截图指纹反推种子 |
| 末影之眼抖动 | 周期性微调末影之眼的飞行目标（±N 格，密钥派生、肉眼看不出），使其不再精确收敛到种子决定的要塞点 | 多次投掷三角定位要塞坐标 |
| 种子完整性看门狗 | 反射定位各世界 NMS seed 字段并固定期望值，定时校验，发现被外部插件/命令篡改立即回滚并写审计 | 运行时 `/setworldseed`、NMS 注入改种 |
| 热切换命令 | `/seedguard toggle <模块> <on\|off>` 无需重启即时开关 salt/防火墙/Tab/监控/看门狗/末影之眼/假种子/总开关，并持久化到 config | 运维灰度、紧急止损 |
| 藏宝图欺骗（默认关） | 改写 `MAP_DATA` 包中的宝藏图标坐标；salt 路线下无需开启 | 埋藏宝藏指纹 |
| 行为监控 | 滚动窗口统计可疑行为，支持 LOG/WARN/KICK/BAN + 审计日志 | 事后追溯与自动处置 |
| 中文 GUI 面板（管理员） | `/seedguard gui` 打开全中文界面：管理员可查看真实种子、附近结构坐标并逐项编辑全部 40 项配置 | 无命令记忆成本的可视化配置与种子查询 |

所有调度使用 Folia 的区域调度器（`regionScheduler` / `globalRegionScheduler` / `player.getScheduler()` / `asyncScheduler`），**不使用 `Bukkit.getScheduler()`**。

## GUI 面板与种子展示

- **管理员**（`seedguard.admin`）：`/seedguard gui` 打开 54 格控制面板，可查看真实世界种子、附近结构坐标（方向 compass），并进入 12 个分类逐项编辑全部 40 项配置。布尔项左键切换、枚举项循环、数值/文本项在聊天栏输入（输入 `cancel` 取消）。改动即写回 `config.yml` 并热应用。
- **普通玩家** ：玩家输入 `/seed` 或 `/seedguard gui` 时显示自己的假种子文字提示，不打开任何界面。内容由 `gui.fake-seed-message` 决定，`%seed%` 占位符替换为假种子。此逻辑位于 Netty 防火墙层，先于 Bukkit 命令事件。若关闭 `gui.player-fake-seed`，`/seed` 仍按防火墙规则拒绝。
- **默认配置即保护全开**：命令防火墙、`/execute` 递归解析、Tab 补全过滤、末影之眼抖动、种子完整性看门狗、假种子（每玩家独立）等反作弊功能默认全部开启。

命令：

- `/seedguard gui` — 管理员打开中文控制面板（全配置 + 真实种子/结构地址）；普通玩家显示假种子文字
- `/seedguard status` — 查看各模块状态与运行状况
- `/seedguard reload` — 重载配置
- `/seedguard secret` — 查看密钥（管理员）
- `/seedguard rotate` — 轮换自己的假种子
- `/seedguard toggle <模块> <on|off>` — 热切换模块（salt \| firewall \| tab \| monitor \| watchdog \| eye \| fake \| locate \| treasure \| all）
- `/seed` — 管理员看真实种子；普通玩家看假种子（由 `gui.player-fake-seed` 控制）

## 致谢

结构盐反射逻辑移植自 [SeedShield](https://github.com/MuNET-OSS/SeedShield)（MIT），并做了 Folia 调度适配与自研整合。网络层使用 [PacketEvents](https://github.com/retrooper/packetevents)（MIT/GPLv3，已 shade）。

## 许可证

本项目采用 MIT 许可证。
