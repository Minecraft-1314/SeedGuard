package com.seedguard.locate;

import com.seedguard.SeedGuardPlugin;
import com.seedguard.crypto.CryptoUtil;
import io.papermc.paper.event.world.StructuresLocateEvent;
import io.papermc.paper.math.Position;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.generator.structure.Structure;

import java.util.logging.Level;

/**
 * Rewrites the result of /locate (via StructuresLocateEvent) to a fake position
 * near the requester, so structure-locate cannot be used to harvest real
 * structure coordinates for seed cracking.
 */
public final class LocateDecoy implements Listener {

    private final SeedGuardPlugin plugin;

    public LocateDecoy(SeedGuardPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLocate(StructuresLocateEvent event) {
        var settings = plugin.getSettings();
        // 主类改为无条件注册后，这里必须自行判断开关
        if (!settings.generalEnabled || !settings.locateDecoyEnabled) return;
        try {
            StructuresLocateEvent.Result result = event.getResult();
            if (result == null) return;

            World world = event.getWorld();
            Location origin = event.getOrigin();
            Structure structure = result.structure();
            if (structure == null) return;

            // clamp：下界 0，上界限制在 MAX_VALUE/2 以内，避免 2*radius+1 溢出使 randomInt 参数倒置
            int radius = Math.min(Integer.MAX_VALUE / 2, Math.max(0, settings.decoyRadius));
            int cx = origin.getBlockX() + CryptoUtil.randomInt(-radius, radius + 1);
            int cz = origin.getBlockZ() + CryptoUtil.randomInt(-radius, radius + 1);
            // 使用请求者所在高度，避免 getHighestBlockYAt 强制加载远处区块
            int y = origin.getBlockY() + 1;
            Location decoy = new Location(world, cx + 0.5, y, cz + 0.5);

            // 调试日志放在写入前：任何失败都保持原 result 不变
            if (settings.debug) {
                plugin.getLogger().info("[LOCATE] " + structure.getKey() + " real="
                        + result.position() + " -> decoy=" + decoy);
            }
            // Folia 26.3 的 Position 没有三 double 的 block 重载，只有 block(Location) /
            // block(int,int,int) / fine(double,double,double)。用 block(Location) 截断为整数块坐标，
            // 语义与原三 double 调用（经构造器隐式取整）一致，且避免编译失败。
            event.setResult(new StructuresLocateEvent.Result(Position.block(decoy), structure));
        } catch (Throwable t) {
            if (settings.debug) {
                plugin.getLogger().log(Level.WARNING, "[LOCATE] failed to decoy result", t);
            }
        }
    }
}
