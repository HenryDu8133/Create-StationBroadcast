package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record UiToastPacket(Component message, boolean error, int durationMs)
        implements CustomPacketPayload {

    public static final Type<UiToastPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "ui_toast"));

    public static final StreamCodec<RegistryFriendlyByteBuf, UiToastPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                ComponentSerialization.STREAM_CODEC.encode(buf, packet.message());
                buf.writeBoolean(packet.error());
                buf.writeVarInt(Math.max(1_000, packet.durationMs()));
            },
            buf -> new UiToastPacket(
                ComponentSerialization.STREAM_CODEC.decode(buf),
                buf.readBoolean(),
                buf.readVarInt()));

    public static void show(ServerPlayer player, String literalMessage, boolean error) {
        if (literalMessage == null || literalMessage.isBlank())
            return;
        show(player, Component.literal(literalMessage), error);
    }

    public static void show(ServerPlayer player, Component message, boolean error) {
        if (player == null || message == null)
            return;
        PacketDistributor.sendToPlayer(player, new UiToastPacket(message, error, 4_500));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(UiToastPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null)
                return;
            if (mc.screen instanceof com.trainbroadcast.client.BroadcastConsoleScreen
                    || mc.screen instanceof com.trainbroadcast.client.BroadcastHostScreen) {
                com.trainbroadcast.client.ClientToasts.show(packet.message(), packet.error(),
                    packet.durationMs());
            } else {
                mc.gui.setOverlayMessage(packet.message(), false);
            }
        });
    }
}
