package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostConfigDataPacket(BlockPos hostPos, String stationId, String chineseName, String notice)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostConfigDataPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_config_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostConfigDataPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.stationId(), 256);
                buf.writeUtf(packet.chineseName(), 256);
                buf.writeUtf(packet.notice(), 256);
            },
            buf -> new BroadcastHostConfigDataPacket(
                buf.readBlockPos(),
                buf.readUtf(256),
                buf.readUtf(256),
                buf.readUtf(256)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostConfigDataPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveHostConfig(packet));
    }
}
