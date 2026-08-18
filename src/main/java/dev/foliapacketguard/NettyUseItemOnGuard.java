package dev.foliapacketguard;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

final class NettyUseItemOnGuard extends ChannelDuplexHandler {
    private static final ConcurrentHashMap<Class<?>, Accessors> ACCESSORS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, MoveAccessors> MOVE_ACCESSORS = new ConcurrentHashMap<>();
    private final FoliaPacketGuardPlugin plugin;
    private final Player player;

    NettyUseItemOnGuard(FoliaPacketGuardPlugin plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
        if (message != null) {
            String className = message.getClass().getName();
            String reason = null;
            if (isType(message.getClass(), "ServerboundUseItemOnPacket")) reason = validate(message);
            else if (isType(message.getClass(), "ServerboundMovePlayerPacket")) reason = validateMove(message);
            else reason = validateServerLaggerPacket(message, className);
            if (reason != null) {
                ConnectionState state = plugin.state(player.getUniqueId());
                GuardConfig config = plugin.guardConfig();
                boolean rateViolation = isRateViolation(reason);
                int points = rateViolation ? 5 : config.kickScore();
                int score = state.addViolation(points, reason, config, System.nanoTime());
                plugin.recordBlock(player, state, reason, score);
                if (!rateViolation || score >= config.kickScore()) {
                    plugin.scheduleDisconnect(player, reason);
                }
                // 超限包始终丢弃；偶发速率尖峰只累计分数，不立即踢出。
                return;
            }
        }
        super.channelRead(context, message);
    }

    private String validate(Object packet) {
        try {
            Accessors a = ACCESSORS.computeIfAbsent(packet.getClass(), NettyUseItemOnGuard::resolve);
            int sequence = ((Number)a.getSequence.invoke(packet)).intValue();
            if (sequence < 0) return "Netty 前置拦截：方块交互 sequence 为负数";
            Object hit = a.getHitResult.invoke(packet);
            if (hit == null) return "Netty 前置拦截：方块交互缺少命中位置";
            Object pos = a.getBlockPos.invoke(hit);
            Object vector = a.getLocation.invoke(hit);
            double blockX = ((Number)a.getBlockX.invoke(pos)).doubleValue() + 0.5;
            double blockY = ((Number)a.getBlockY.invoke(pos)).doubleValue() + 0.5;
            double blockZ = ((Number)a.getBlockZ.invoke(pos)).doubleValue() + 0.5;
            double vectorX = ((Number)a.getVectorX.invoke(vector)).doubleValue();
            double vectorY = ((Number)a.getVectorY.invoke(vector)).doubleValue();
            double vectorZ = ((Number)a.getVectorZ.invoke(vector)).doubleValue();
            GuardConfig c = plugin.guardConfig();
            if (PacketRules.invalidPosition(blockX, blockY, blockZ, c))
                return "Netty 前置拦截：方块交互坐标越界";
            if (PacketRules.invalidInteractionDistance(player.getX(), player.getY(), player.getZ(),
                    blockX, blockY, blockZ, c.maxInteractDistance()))
                return "Netty 前置拦截：方块交互目标距离异常";
            if (PacketRules.invalidInteractionDistance(player.getX(), player.getY(), player.getZ(),
                    vectorX, vectorY, vectorZ, c.maxInteractDistance()))
                return "Netty 前置拦截：方块交互向量距离异常";
            ConnectionState state = plugin.state(player.getUniqueId());
            long now = System.nanoTime();
            if (burst(state, "use-item-on-second", c.interactPerSecond(), 1000, now)
                    || burst(state, "use-item-on-burst", c.interactBurst(), c.interactBurstWindowMillis(), now))
                return "ServerLagger/InteractBlock 洪泛";
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "Netty 前置拦截：交互包解析异常(" + ex.getClass().getSimpleName() + ")";
        }
        return null;
    }

    private String validateMove(Object packet) {
        try {
            MoveAccessors a = MOVE_ACCESSORS.computeIfAbsent(packet.getClass(), NettyUseItemOnGuard::resolveMove);
            boolean hasPosition = (boolean)a.hasPosition.invoke(packet);
            boolean hasRotation = (boolean)a.hasRotation.invoke(packet);
            double x = ((Number)a.getX.invoke(packet, player.getX())).doubleValue();
            double y = ((Number)a.getY.invoke(packet, player.getY())).doubleValue();
            double z = ((Number)a.getZ.invoke(packet, player.getZ())).doubleValue();
            float yaw = ((Number)a.getYRot.invoke(packet, player.getYaw())).floatValue();
            float pitch = ((Number)a.getXRot.invoke(packet, player.getPitch())).floatValue();
            if (hasPosition && PacketRules.invalidPosition(x, y, z, plugin.guardConfig()))
                return "Netty 前置拦截：移动坐标包含非有限值或越界值";
            if (hasRotation && PacketRules.invalidRotation(yaw, pitch))
                return "Netty 前置拦截：移动旋转值异常";
            ConnectionState state = plugin.state(player.getUniqueId());
            GuardConfig c = plugin.guardConfig();
            long now = System.nanoTime();
            if (burst(state, "movement-second", c.movementPerSecond(), 1000, now)
                    || burst(state, "movement-burst", c.movementBurst(), c.movementBurstWindowMillis(), now))
                return "ServerLagger/MovementSpam 移动包洪泛";
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "Netty 前置拦截：移动包解析异常(" + ex.getClass().getSimpleName() + ")";
        }
        return null;
    }

    private String validateServerLaggerPacket(Object packet, String className) {
        long now = System.nanoTime();
        ConnectionState state = plugin.state(player.getUniqueId());
        GuardConfig c = plugin.guardConfig();
        try {
            if (className.endsWith("ServerboundUseItemPacket")) {
                int sequence = ((Number)packet.getClass().getMethod("getSequence").invoke(packet)).intValue();
                float yaw = ((Number)packet.getClass().getMethod("getYRot").invoke(packet)).floatValue();
                float pitch = ((Number)packet.getClass().getMethod("getXRot").invoke(packet)).floatValue();
                if (sequence < 0) return "ServerLagger/InteractItem：sequence 为负数";
                if (PacketRules.invalidRotation(yaw, pitch)) return "ServerLagger/InteractItem：旋转值异常";
                if (burst(state, "use-item-second", c.interactPerSecond(), 1000, now)
                        || burst(state, "use-item-burst", c.interactBurst(), c.interactBurstWindowMillis(), now))
                    return "ServerLagger/InteractItem 洪泛";
            } else if (className.endsWith("ServerboundContainerClickPacket")) {
                int container = number(packet, "containerId");
                int stateId = number(packet, "stateId");
                int slot = number(packet, "slotNum");
                int button = number(packet, "buttonNum");
                // QUICK_CRAFT 的 buttonNum 会编码拖拽阶段，合法值可达到 10；
                // 一键整理也会在同一网络批次发送几十个合法点击，不能使用 12/50ms 的微突发阈值。
                if (container < 0 || container > 127 || stateId < 0 || slot < -999 || slot > 200
                        || !PacketRules.validContainerButton(button))
                    return "ServerLagger/InvalidClickSlot：容器字段非法";
                if (burst(state, "container-click", c.inventoryPerSecond(), 1000, now))
                    return "ServerLagger/Window/Armor/Swap 容器洪泛";
            } else if (className.endsWith("ServerboundPlaceRecipePacket")) {
                if (burst(state, "recipe", c.recipePerSecond(), 1000, now)) return "ServerLagger/Crafting 配方洪泛";
            } else if (className.endsWith("ServerboundPaddleBoatPacket")) {
                if (burst(state, "boat", c.vehiclePerSecond(), 1000, now)) return "ServerLagger/Boat 载具输入洪泛";
            } else if (className.endsWith("ServerboundMoveVehiclePacket")) {
                Object vector = packet.getClass().getMethod("position").invoke(packet);
                double x = doubleNumber(vector, "x"), y = doubleNumber(vector, "y"), z = doubleNumber(vector, "z");
                float yaw = ((Number)packet.getClass().getMethod("yRot").invoke(packet)).floatValue();
                float pitch = ((Number)packet.getClass().getMethod("xRot").invoke(packet)).floatValue();
                if (PacketRules.invalidPosition(x, y, z, c) || PacketRules.invalidRotation(yaw, pitch))
                    return "ServerLagger/Vehicle：载具位置或旋转非法";
                if (burst(state, "vehicle", c.vehiclePerSecond(), 1000, now)) return "ServerLagger/Vehicle 载具移动洪泛";
            } else if (className.endsWith("ServerboundSetCarriedItemPacket")) {
                int slot = number(packet, "getSlot");
                if (slot < 0 || slot > 8) return "ServerLagger/SwitchSlot：快捷栏槽位非法";
                if (burst(state, "carried", c.carriedItemPerSecond(), 1000, now)) return "ServerLagger/SwitchSlot 快捷栏洪泛";
            } else if (className.endsWith("ServerboundPlayerActionPacket")) {
                int sequence = number(packet, "getSequence");
                Object action = packet.getClass().getMethod("getAction").invoke(packet);
                String actionName = action instanceof Enum<?> value ? value.name() : String.valueOf(action);
                // RELEASE_USE_ITEM、DROP_ITEM、DROP_ALL_ITEMS 等动作按协议使用 BlockPos.ZERO，
                // 该位置不是交互目标，不能拿来与玩家坐标做距离校验。
                if (PacketRules.playerActionUsesBlockPosition(actionName)) {
                    Object pos = packet.getClass().getMethod("getPos").invoke(packet);
                    double x = number(pos, "getX"), y = number(pos, "getY"), z = number(pos, "getZ");
                    if (PacketRules.invalidInteractionDistance(player.getX(), player.getY(), player.getZ(), x, y, z, 32))
                        return "ServerLagger/PlayerAction：方块动作目标距离异常";
                }
                // sequence 在部分合法的非方块动作中是占位值，不作为踢出依据。
                if (burst(state, "action", c.actionPerSecond(), 1000, now)) return "ServerLagger/PlayerAction 玩家动作洪泛";
            } else if (className.endsWith("ServerboundCommandSuggestionPacket")) {
                String command = (String)packet.getClass().getMethod("getCommand").invoke(packet);
                if (invalidCommand(command, c)) return "ServerLagger/Selector：命令补全载荷异常";
                if (burst(state, "suggest", c.commandSuggestionPerSecond(), 1000, now)) return "ServerLagger/Selector 命令补全洪泛";
            } else if (className.endsWith("ServerboundChatCommandPacket")) {
                String command = (String)packet.getClass().getMethod("command").invoke(packet);
                if (invalidCommand(command, c)) return "ServerLagger/命令模式：命令载荷异常";
                if (burst(state, "command", c.commandPerSecond(), 1000, now)) return "ServerLagger/命令模式洪泛";
            } else if (className.endsWith("ServerboundChatCommandSignedPacket")) {
                String command = stringMethod(packet, "command");
                if (invalidCommand(command, c)) return "ServerLagger/命令模式：签名命令载荷异常";
                if (burst(state, "command", c.commandPerSecond(), 1000, now)) return "ServerLagger/签名命令洪泛";
            } else if (className.endsWith("ServerboundKeepAlivePacket")) {
                if (burst(state, "keepalive", c.keepAlivePerSecond(), 1000, now)) return "ServerLagger/Console KeepAlive 洪泛";
            } else if (className.endsWith("ServerboundSwingPacket")) {
                if (burst(state, "swing", c.swingPerSecond(), 1000, now)) return "ServerLagger/Armor 动作洪泛";
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "ServerLagger 包解析异常：" + className.substring(className.lastIndexOf('.') + 1);
        }
        return null;
    }

    private boolean isType(Class<?> type, String simpleName) {
        Class<?> current = type;
        while (current != null) {
            String name = current.getName();
            if (current.getSimpleName().equals(simpleName) || name.endsWith("." + simpleName)
                    || name.contains("$" + simpleName + "$")) return true;
            current = current.getSuperclass();
        }
        return false;
    }

    private boolean burst(ConnectionState state, String key, int limit, int millis, long now) {
        return state.exceeds("netty-" + key, limit, millis * 1_000_000L, now);
    }

    static boolean isRateViolation(String reason) {
        return reason != null && reason.contains("洪泛");
    }

    private boolean invalidCommand(String command, GuardConfig c) {
        return command == null || command.length() > c.commandMaxLength()
                || PacketRules.commandComplexity(command) > c.commandMaxComplexity();
    }

    private int number(Object target, String method) throws ReflectiveOperationException {
        return ((Number)target.getClass().getMethod(method).invoke(target)).intValue();
    }

    private double doubleNumber(Object target, String method) throws ReflectiveOperationException {
        return ((Number)target.getClass().getMethod(method).invoke(target)).doubleValue();
    }

    private String stringMethod(Object target, String method) throws ReflectiveOperationException {
        return (String)target.getClass().getMethod(method).invoke(target);
    }

    private static MoveAccessors resolveMove(Class<?> packetClass) {
        try {
            Class<?> base = packetClass;
            while (base != null && !base.getSimpleName().equals("ServerboundMovePlayerPacket")) base = base.getSuperclass();
            if (base == null) throw new NoSuchMethodException("ServerboundMovePlayerPacket base");
            return new MoveAccessors(base.getMethod("hasPosition"), base.getMethod("hasRotation"),
                    base.getMethod("getX", double.class), base.getMethod("getY", double.class),
                    base.getMethod("getZ", double.class), base.getMethod("getYRot", float.class),
                    base.getMethod("getXRot", float.class));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Accessors resolve(Class<?> packetClass) {
        try {
            Method sequence = packetClass.getMethod("getSequence");
            Method hit = packetClass.getMethod("getHitResult");
            Class<?> hitClass = hit.getReturnType();
            Method blockPos = hitClass.getMethod("getBlockPos");
            Method location = hitClass.getMethod("getLocation");
            Class<?> blockClass = blockPos.getReturnType();
            Class<?> vectorClass = location.getReturnType();
            return new Accessors(sequence, hit, blockPos, location,
                    blockClass.getMethod("getX"), blockClass.getMethod("getY"), blockClass.getMethod("getZ"),
                    vectorClass.getMethod("x"), vectorClass.getMethod("y"), vectorClass.getMethod("z"));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Accessors(Method getSequence, Method getHitResult, Method getBlockPos, Method getLocation,
                             Method getBlockX, Method getBlockY, Method getBlockZ,
                             Method getVectorX, Method getVectorY, Method getVectorZ) {}

    private record MoveAccessors(Method hasPosition, Method hasRotation,
                                 Method getX, Method getY, Method getZ,
                                 Method getYRot, Method getXRot) {}
}
