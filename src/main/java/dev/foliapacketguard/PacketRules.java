package dev.foliapacketguard;

public final class PacketRules {
    private PacketRules() {}

    public static boolean invalidPosition(double x, double y, double z, GuardConfig c) {
        return !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > c.maxXZ() || Math.abs(z) > c.maxXZ()
                || y < c.minY() || y > c.maxY();
    }

    public static boolean invalidRotation(float yaw, float pitch) {
        return !Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90.01F;
    }

    public static boolean invalidInteractionDistance(double playerX, double playerY, double playerZ,
                                                     double targetX, double targetY, double targetZ,
                                                     double maxDistance) {
        if (!Double.isFinite(playerX) || !Double.isFinite(playerY) || !Double.isFinite(playerZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetY) || !Double.isFinite(targetZ)) {
            return true;
        }
        double dx = targetX - playerX;
        double dy = targetY - playerY;
        double dz = targetZ - playerZ;
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        return !Double.isFinite(distanceSquared) || distanceSquared > maxDistance * maxDistance;
    }

    public static boolean validContainerButton(int button) {
        // 常规点击使用 0..8；QUICK_CRAFT 使用 stage/type 位编码，原版可产生 9 和 10。
        return button >= 0 && button <= 10;
    }

    public static boolean playerActionUsesBlockPosition(String actionName) {
        return "START_DESTROY_BLOCK".equals(actionName)
                || "ABORT_DESTROY_BLOCK".equals(actionName)
                || "STOP_DESTROY_BLOCK".equals(actionName);
    }

    public static int commandComplexity(String command) {
        if (command == null || command.isEmpty()) return 0;
        int score = 0;
        int depth = 0;
        int repeatedMeta = 0;
        char previous = 0;
        for (int i = 0; i < command.length(); i++) {
            char ch = command.charAt(i);
            if (ch == '[' || ch == '{' || ch == '(') {
                depth++;
                score += 2 + depth;
            } else if (ch == ']' || ch == '}' || ch == ')') {
                depth = Math.max(0, depth - 1);
            }
            if ("*+?{}[]()|.^$".indexOf(ch) >= 0) {
                score++;
                repeatedMeta = ch == previous ? repeatedMeta + 1 : 1;
                if (repeatedMeta > 4) score += repeatedMeta;
            } else {
                repeatedMeta = 0;
            }
            previous = ch;
        }
        return score;
    }
}
