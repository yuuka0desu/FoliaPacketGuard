package dev.foliapacketguard;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class ConnectionState {
    private static final long WINDOW_NANOS = 1_000_000_000L;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final AtomicInteger score = new AtomicInteger();
    private volatile long lastScoreUpdate = System.nanoTime();
    private volatile long lastLog;
    private volatile String lastReason = "无";
    private final long created = System.nanoTime();

    public boolean exceeds(String key, int limit, long now) {
        return exceeds(key, limit, WINDOW_NANOS, now);
    }

    public boolean exceeds(String key, int limit, long windowNanos, long now) {
        Window window = windows.computeIfAbsent(key, unused -> new Window(now));
        synchronized (window) {
            if (now - window.started >= windowNanos) {
                window.started = now;
                window.count = 0;
            }
            return ++window.count > limit;
        }
    }

    public int addViolation(int points, String reason, GuardConfig config, long now) {
        decay(config, now);
        lastReason = reason;
        return score.addAndGet(points);
    }

    public int score(GuardConfig config, long now) {
        decay(config, now);
        return score.get();
    }

    private synchronized void decay(GuardConfig config, long now) {
        long elapsed = now - lastScoreUpdate;
        if (elapsed < WINDOW_NANOS) return;
        long seconds = elapsed / WINDOW_NANOS;
        int amount = (int)Math.min(Integer.MAX_VALUE, seconds * config.scoreDecayPerSecond());
        score.updateAndGet(value -> Math.max(0, value - amount));
        lastScoreUpdate += seconds * WINDOW_NANOS;
    }

    public boolean shouldLog(GuardConfig config, long nowMillis) {
        long cooldown = config.logCooldownSeconds() * 1000L;
        if (nowMillis - lastLog < cooldown) return false;
        lastLog = nowMillis;
        return true;
    }

    public String lastReason() { return lastReason; }
    public long ageMillis(long now) { return (now - created) / 1_000_000L; }

    private static final class Window {
        private long started;
        private int count;
        private Window(long started) { this.started = started; }
    }
}
