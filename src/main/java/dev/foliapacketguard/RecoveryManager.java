package dev.foliapacketguard;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class RecoveryManager {
    private final FoliaPacketGuardPlugin plugin;
    private final Path recoveryDirectory;
    private final Deque<PacketIncident> incidents = new ConcurrentLinkedDeque<>();
    private final AtomicBoolean tripped = new AtomicBoolean();
    private volatile boolean armed;
    private volatile WatchdogObserver observer;

    RecoveryManager(FoliaPacketGuardPlugin plugin) {
        this.plugin = plugin;
        this.recoveryDirectory = plugin.getDataFolder().toPath().resolve("recovery");
        this.armed = plugin.guardConfig().recoveryEnabled();
    }

    void start() {
        try {
            Files.createDirectories(recoveryDirectory);
        } catch (IOException ex) {
            plugin.getLogger().severe("创建恢复目录失败: " + ex);
            armed = false;
            return;
        }
        observer = new WatchdogObserver(plugin, this);
        observer.start();
        scheduleCheckpoint();
    }

    void stop() {
        if (observer != null) observer.shutdown();
    }

    void record(Player player, String ip, String reason) {
        long now = System.currentTimeMillis();
        incidents.addLast(new PacketIncident(now, player.getName(), player.getUniqueId().toString(), ip, reason));
        long oldest = now - TimeUnit.MINUTES.toMillis(5);
        while (!incidents.isEmpty() && incidents.peekFirst().timestampMillis() < oldest) incidents.pollFirst();
    }

    List<PacketIncident> attributedIncidents(long now) {
        long cutoff = now - TimeUnit.SECONDS.toMillis(plugin.guardConfig().attributionWindowSeconds());
        List<PacketIncident> result = new ArrayList<>();
        for (PacketIncident incident : incidents) if (incident.timestampMillis() >= cutoff) result.add(incident);
        return result;
    }

    void trip(String world, String chunk, Thread thread, long elapsedMillis) {
        if (!armed || !tripped.compareAndSet(false, true)) return;
        long now = System.currentTimeMillis();
        try {
            String json = crashJson(now, world, chunk, thread, elapsedMillis, attributedIncidents(now));
            DurableFiles.writeAtomic(recoveryDirectory.resolve("pending-crash.json"), json);
            DurableFiles.writeAtomic(recoveryDirectory.resolve("RECOVERY_REQUIRED"),
                    "exitCode=" + plugin.guardConfig().haltExitCode() + "\ntimestamp=" + now + "\n");
            plugin.getLogger().severe("Region Tick 超时 " + elapsedMillis + "ms，恢复事务已强制落盘，JVM 即将熔断。");
        } catch (Throwable ex) {
            plugin.getLogger().severe("写入恢复事务失败，取消自动熔断以保护现有世界: " + ex);
            tripped.set(false);
            return;
        }
        System.err.flush();
        System.out.flush();
        Runtime.getRuntime().halt(plugin.guardConfig().haltExitCode());
    }

    String status() {
        String observerState = observer == null ? "not-started" : observer.status();
        return "armed=" + armed + ", tripped=" + tripped.get() + ", watchdog=" + observerState
                + ", incidents=" + incidents.size();
    }

    void setArmed(boolean armed) {
        this.armed = armed;
    }

    void requestCheckpoint(boolean stopServer) throws IOException {
        long now = System.currentTimeMillis();
        DurableFiles.writeAtomic(recoveryDirectory.resolve("CHECKPOINT_REQUESTED"),
                "timestamp=" + now + "\nreason=scheduled-maintenance\n");
        if (stopServer) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
                Bukkit.broadcast(net.kyori.adventure.text.Component.text("服务器正在创建离线一致检查点，即将自动重启。"));
                Bukkit.shutdown();
            });
        }
    }

    void writeTestMarker() throws IOException {
        DurableFiles.writeAtomic(recoveryDirectory.resolve("TEST_RECOVERY_MARKER"),
                "timestamp=" + System.currentTimeMillis() + "\n");
    }

    private void scheduleCheckpoint() {
        if (!plugin.guardConfig().scheduledCheckpointsEnabled()) {
            plugin.getLogger().info("定时离线检查点未启用；可使用 /fpg recovery checkpoint 手动创建。");
            return;
        }
        int minutes = plugin.guardConfig().checkpointIntervalMinutes();
        if (minutes <= 0) return;
        long ticks = Math.max(20L, minutes * 60L * 20L);
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, task -> {
            try {
                requestCheckpoint(true);
            } catch (IOException ex) {
                plugin.getLogger().severe("请求离线检查点失败: " + ex);
            }
        }, ticks);
    }

    private String crashJson(long timestamp, String world, String chunk, Thread thread,
                             long elapsedMillis, List<PacketIncident> attributed) {
        StringBuilder out = new StringBuilder(4096);
        out.append("{\n  \"timestamp\":").append(timestamp)
                .append(",\n  \"instant\":\"").append(escape(Instant.ofEpochMilli(timestamp).toString())).append("\"")
                .append(",\n  \"world\":\"").append(escape(world)).append("\"")
                .append(",\n  \"chunk\":\"").append(escape(chunk)).append("\"")
                .append(",\n  \"elapsedMillis\":").append(elapsedMillis)
                .append(",\n  \"thread\":\"").append(escape(thread == null ? "unknown" : thread.getName())).append("\"")
                .append(",\n  \"stack\":[");
        if (thread != null) {
            StackTraceElement[] stack = thread.getStackTrace();
            for (int i = 0; i < stack.length; i++) {
                if (i > 0) out.append(',');
                out.append("\n    \"").append(escape(stack[i].toString())).append("\"");
            }
        }
        out.append("\n  ],\n  \"triggerCandidates\":[");
        for (int i = 0; i < attributed.size(); i++) {
            PacketIncident p = attributed.get(i);
            if (i > 0) out.append(',');
            out.append("\n    {\"timestamp\":").append(p.timestampMillis())
                    .append(",\"player\":\"").append(escape(p.playerName()))
                    .append("\",\"uuid\":\"").append(escape(p.uuid()))
                    .append("\",\"ip\":\"").append(escape(p.ip()))
                    .append("\",\"reason\":\"").append(escape(p.reason())).append("\"}");
        }
        out.append("\n  ],\n  \"onlinePlayers\":[");
        int index = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (index++ > 0) out.append(',');
            out.append("\n    {\"name\":\"").append(escape(player.getName()))
                    .append("\",\"uuid\":\"").append(player.getUniqueId()).append("\"}");
        }
        return out.append("\n  ]\n}\n").toString();
    }

    private String escape(String value) {
        if (value == null) return "unknown";
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }
}
