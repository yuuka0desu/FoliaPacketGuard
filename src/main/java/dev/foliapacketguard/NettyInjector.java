package dev.foliapacketguard;

import io.netty.channel.Channel;
import io.netty.channel.ChannelPipeline;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class NettyInjector {
    private static final String HANDLER = "folia_packet_guard_serverlagger";
    private final FoliaPacketGuardPlugin plugin;

    NettyInjector(FoliaPacketGuardPlugin plugin) {
        this.plugin = plugin;
    }

    void inject(Player player) {
        try {
            Channel channel = channel(player);
            channel.eventLoop().execute(() -> {
                ChannelPipeline pipeline = channel.pipeline();
                if (pipeline.get(HANDLER) != null) return;
                NettyUseItemOnGuard guard = new NettyUseItemOnGuard(plugin, player);
                if (pipeline.get("packet_handler") != null) pipeline.addBefore("packet_handler", HANDLER, guard);
                else pipeline.addLast(HANDLER, guard);
                plugin.getLogger().info("已为玩家 " + player.getName() + " 安装 Netty ServerLagger 全包防护。");
            });
        } catch (ReflectiveOperationException | RuntimeException ex) {
            plugin.getLogger().severe("为玩家 " + player.getName() + " 安装 Netty 防护失败: " + ex);
        }
    }

    void remove(Player player) {
        try {
            Channel channel = channel(player);
            channel.eventLoop().execute(() -> {
                if (channel.pipeline().get(HANDLER) != null) channel.pipeline().remove(HANDLER);
            });
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private Channel channel(Player player) throws ReflectiveOperationException {
        Method getHandle = player.getClass().getMethod("getHandle");
        Object serverPlayer = getHandle.invoke(player);
        Field connectionField = serverPlayer.getClass().getField("connection");
        Object packetListener = connectionField.get(serverPlayer);
        Field networkConnectionField = findField(packetListener.getClass(), "connection");
        Object networkConnection = networkConnectionField.get(packetListener);
        Field channelField = findField(networkConnection.getClass(), "channel");
        return (Channel)channelField.get(networkConnection);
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
}
