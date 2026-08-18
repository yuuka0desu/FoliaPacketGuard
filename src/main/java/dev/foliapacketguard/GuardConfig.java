package dev.foliapacketguard;

import org.bukkit.configuration.file.FileConfiguration;

public record GuardConfig(
        double maxXZ, double minY, double maxY, double maxInteractDistance,
        int movementPerSecond, int movementBurst, int movementBurstWindowMillis, int vehiclePerSecond,
        int interactPerSecond, int interactBurst, int interactBurstWindowMillis,
        int inventoryPerSecond, int actionPerSecond, int carriedItemPerSecond, int swingPerSecond,
        int recipePerSecond, int commandPerSecond, int commandSuggestionPerSecond, int commandMaxLength,
        int commandMaxComplexity, int keepAlivePerSecond,
        int kickScore, int scoreDecayPerSecond, int logCooldownSeconds,
        String disconnectMessage,
        boolean recoveryEnabled, int tickTimeoutSeconds, int attributionWindowSeconds,
        boolean scheduledCheckpointsEnabled, int checkpointIntervalMinutes, int retainedCheckpoints, int haltExitCode,
        boolean quarantineTriggerCandidate, int maxConsecutiveRecoveries,
        int recoveryLoopWindowSeconds) {

    public static GuardConfig load(FileConfiguration c) {
        return new GuardConfig(
                c.getDouble("coordinate.max-xz", 29_999_984.0),
                c.getDouble("coordinate.min-y", -2048.0),
                c.getDouble("coordinate.max-y", 2048.0),
                c.getDouble("coordinate.max-interact-distance", 32.0),
                c.getInt("limits.movement-per-second", 400),
                c.getInt("limits.movement-burst", 80),
                c.getInt("limits.movement-burst-window-millis", 100),
                c.getInt("limits.vehicle-per-second", 240),
                c.getInt("limits.interact-per-second", 240),
                c.getInt("limits.interact-burst", 48),
                c.getInt("limits.interact-burst-window-millis", 100),
                c.getInt("limits.inventory-per-second", 400),
                c.getInt("limits.action-per-second", 300),
                c.getInt("limits.carried-item-per-second", 240),
                c.getInt("limits.swing-per-second", 300),
                c.getInt("limits.recipe-per-second", 160),
                c.getInt("limits.command-per-second", 30),
                c.getInt("limits.command-suggestion-per-second", 60),
                c.getInt("limits.command-max-length", 2048),
                c.getInt("limits.command-max-complexity", 240),
                c.getInt("limits.keepalive-per-second", 80),
                c.getInt("response.violation-score-to-kick", 30),
                c.getInt("response.score-decay-per-second", 3),
                c.getInt("response.log-cooldown-seconds", 10),
                c.getString("response.disconnect-message", "连接包含异常数据，已由服务器防护拦截。"),
                c.getBoolean("recovery.enabled", true),
                c.getInt("recovery.tick-timeout-seconds", 15),
                c.getInt("recovery.attribution-window-seconds", 10),
                c.getBoolean("recovery.scheduled-checkpoints-enabled", false),
                c.getInt("recovery.offline-checkpoint-interval-minutes", 30),
                c.getInt("recovery.retained-checkpoints", 3),
                c.getInt("recovery.halt-exit-code", 72),
                c.getBoolean("recovery.quarantine-trigger-candidate", true),
                c.getInt("recovery.max-consecutive-recoveries", 3),
                c.getInt("recovery.recovery-loop-window-seconds", 300));
    }
}
