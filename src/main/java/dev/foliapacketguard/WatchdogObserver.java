package dev.foliapacketguard;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class WatchdogObserver extends Thread {
    private final FoliaPacketGuardPlugin plugin;
    private final RecoveryManager recovery;
    private volatile boolean running = true;
    private volatile String status = "initializing";
    private Object watchdog;
    private Field ticksField;
    private Field startField;
    private Field handleField;
    private Field threadField;

    WatchdogObserver(FoliaPacketGuardPlugin plugin, RecoveryManager recovery) {
        super("FoliaPacketGuard Recovery Observer");
        setDaemon(true);
        this.plugin = plugin;
        this.recovery = recovery;
    }

    @Override
    public void run() {
        try {
            resolve();
            status = "available";
            plugin.getLogger().info("Folia Watchdog 观察器已就绪，超时阈值="
                    + plugin.guardConfig().tickTimeoutSeconds() + "秒。");
        } catch (Throwable ex) {
            status = "watchdog-unavailable:" + ex.getClass().getSimpleName();
            plugin.getLogger().severe("Folia Watchdog 反射接口不可用，自动熔断已降级关闭；Netty 防护继续运行。详情: " + ex);
            return;
        }
        while (running) {
            try {
                inspect();
                Thread.sleep(250L);
            } catch (InterruptedException ignored) {
                return;
            } catch (Throwable ex) {
                status = "watchdog-unavailable:" + ex.getClass().getSimpleName();
                plugin.getLogger().severe("Folia Watchdog 观察失败，自动熔断停止: " + ex);
                return;
            }
        }
    }

    String status() { return status; }
    void shutdown() { running = false; interrupt(); }

    private void resolve() throws ReflectiveOperationException {
        Class<?> scheduler = Class.forName("io.papermc.paper.threadedregions.TickRegionScheduler");
        Field watchdogField = scheduler.getField("WATCHDOG_THREAD");
        watchdog = watchdogField.get(null);
        ticksField = watchdog.getClass().getDeclaredField("ticks");
        ticksField.setAccessible(true);
        Class<?> runningTick = Class.forName("io.papermc.paper.threadedregions.FoliaWatchdogThread$RunningTick");
        startField = runningTick.getField("start");
        handleField = runningTick.getField("handle");
        threadField = runningTick.getField("thread");
    }

    private void inspect() throws ReflectiveOperationException {
        Object rawTicks = ticksField.get(watchdog);
        List<?> snapshot;
        synchronized (rawTicks) {
            snapshot = new ArrayList<>((Collection<?>)rawTicks);
        }
        long now = System.nanoTime();
        long timeoutNanos = TimeUnit.SECONDS.toNanos(plugin.guardConfig().tickTimeoutSeconds());
        for (Object tick : snapshot) {
            long start = startField.getLong(tick);
            long elapsed = now - start;
            if (elapsed < timeoutNanos) continue;
            Object handle = handleField.get(tick);
            Thread thread = (Thread)threadField.get(tick);
            RegionDescription description = describe(handle);
            recovery.trip(description.world, description.chunk, thread, TimeUnit.NANOSECONDS.toMillis(elapsed));
            return;
        }
    }

    private RegionDescription describe(Object handle) {
        try {
            Field regionField = findField(handle.getClass(), "region");
            Object tickRegionData = regionField.get(handle);
            Field worldField = findField(tickRegionData.getClass(), "world");
            Object serverLevel = worldField.get(tickRegionData);
            Object craftWorld = serverLevel.getClass().getMethod("getWorld").invoke(serverLevel);
            String world = String.valueOf(craftWorld.getClass().getMethod("getName").invoke(craftWorld));
            Field threadedRegionField = findField(tickRegionData.getClass(), "region");
            Object threadedRegion = threadedRegionField.get(tickRegionData);
            Method centerMethod = threadedRegion.getClass().getMethod("getCenterChunk");
            return new RegionDescription(world, String.valueOf(centerMethod.invoke(threadedRegion)));
        } catch (Throwable ignored) {
            return new RegionDescription("unknown", "unknown");
        }
    }

    private Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private record RegionDescription(String world, String chunk) {}
}
