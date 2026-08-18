package dev.foliapacketguard;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class FoliaPacketGuardPlugin extends JavaPlugin implements Listener {
    private final Map<UUID, ConnectionState> states = new ConcurrentHashMap<>();
    private final AtomicLong blocked = new AtomicLong();
    private final AtomicLong disconnected = new AtomicLong();
    private volatile GuardConfig guardConfig;
    private NettyInjector nettyInjector;
    private RecoveryManager recoveryManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        reloadGuardConfig();
        getServer().getPluginManager().registerEvents(this, this);
        nettyInjector = new NettyInjector(this);
        for (Player player : Bukkit.getOnlinePlayers()) nettyInjector.inject(player);
        recoveryManager = new RecoveryManager(this);
        recoveryManager.start();
        getLogger().info("已启用独立 Netty 入站防护与 Region 超时恢复控制器。");
    }

    @Override
    public void onDisable() {
        if (recoveryManager != null) recoveryManager.stop();
        if (nettyInjector != null) for (Player player : Bukkit.getOnlinePlayers()) nettyInjector.remove(player);
        states.clear();
    }

    GuardConfig guardConfig() { return guardConfig; }
    ConnectionState state(UUID uuid) { return states.computeIfAbsent(uuid, unused -> new ConnectionState()); }

    private void reloadGuardConfig() {
        reloadConfig();
        guardConfig = GuardConfig.load(getConfig());
    }

    void recordBlock(Player player, ConnectionState state, String reason, int score) {
        blocked.incrementAndGet();
        String ip = address(player);
        if (recoveryManager != null) recoveryManager.record(player, ip, reason);
        if (!state.shouldLog(guardConfig, System.currentTimeMillis())) return;
        getLogger().warning("拦截玩家 " + player.getName() + " (" + player.getUniqueId() + ", " + ip
                + ")：" + reason + "，当前违规分数=" + score);
    }

    void scheduleDisconnect(Player player, String reason) {
        if (!player.isOnline()) return;
        player.getScheduler().run(this, task -> {
            if (!player.isOnline()) return;
            disconnected.incrementAndGet();
            executeResponses(player, reason);
            player.kick(Component.text(guardConfig.disconnectMessage()));
        }, null);
    }

    private void executeResponses(Player player, String reason) {
        for (String configured : getConfig().getStringList("response.commands")) {
            String command = configured
                    .replace("%player%", player.getName())
                    .replace("%uuid%", player.getUniqueId().toString())
                    .replace("%ip%", address(player))
                    .replace("%reason%", sanitize(reason));
            Bukkit.getGlobalRegionScheduler().execute(this, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
        }
    }

    private String address(Player player) {
        InetSocketAddress address = player.getAddress();
        return address == null || address.getAddress() == null ? "unknown" : address.getAddress().getHostAddress();
    }

    private String sanitize(String text) {
        return text.replace('\n', ' ').replace('\r', ' ').replace(';', ' ');
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        nettyInjector.inject(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        nettyInjector.remove(event.getPlayer());
        states.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("foliapacketguard.admin")) {
            sender.sendMessage(ChatColor.RED + "权限不足。");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sender.sendMessage(ChatColor.GREEN + "FoliaPacketGuard 正在运行");
            sender.sendMessage(ChatColor.GRAY + "活跃状态: " + states.size() + "，已拦截: " + blocked.get()
                    + "，已断开: " + disconnected.get());
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadGuardConfig();
            sender.sendMessage(ChatColor.GREEN + "配置已重载。现有连接状态已保留。");
            return true;
        }
        if (args[0].equalsIgnoreCase("recovery")) {
            if (args.length < 2 || args[1].equalsIgnoreCase("status")) {
                sender.sendMessage(ChatColor.AQUA + "恢复状态: " + recoveryManager.status());
                return true;
            }
            if (args[1].equalsIgnoreCase("arm")) {
                recoveryManager.setArmed(true);
                sender.sendMessage(ChatColor.GREEN + "Region 超时熔断已启用。");
                return true;
            }
            if (args[1].equalsIgnoreCase("disarm")) {
                recoveryManager.setArmed(false);
                sender.sendMessage(ChatColor.YELLOW + "Region 超时熔断已暂停；Netty 防护仍运行。");
                return true;
            }
            try {
                if (args[1].equalsIgnoreCase("checkpoint")) {
                    recoveryManager.requestCheckpoint(true);
                    sender.sendMessage(ChatColor.GREEN + "已请求受控停服并创建离线检查点。");
                    return true;
                }
                if (args[1].equalsIgnoreCase("test-marker")) {
                    recoveryManager.writeTestMarker();
                    sender.sendMessage(ChatColor.GREEN + "监督器测试标记已强制落盘，不会停止 JVM。");
                    return true;
                }
            } catch (Exception ex) {
                sender.sendMessage(ChatColor.RED + "恢复操作失败: " + ex.getMessage());
                return true;
            }
        }
        if (args[0].equalsIgnoreCase("inspect") && args.length >= 2) {
            Player player = Bukkit.getPlayerExact(args[1]);
            if (player == null) {
                sender.sendMessage(ChatColor.RED + "玩家不在线。");
                return true;
            }
            ConnectionState state = states.get(player.getUniqueId());
            if (state == null) {
                sender.sendMessage(ChatColor.GRAY + "该玩家尚无防护状态记录。");
            } else {
                sender.sendMessage(ChatColor.YELLOW + player.getName() + "：分数="
                        + state.score(guardConfig, System.nanoTime()) + "，最近原因=" + state.lastReason());
            }
            return true;
        }
        sender.sendMessage(ChatColor.YELLOW + "/" + label + " <reload|status|inspect 玩家|recovery status|checkpoint|arm|disarm|test-marker>");
        return true;
    }
}
