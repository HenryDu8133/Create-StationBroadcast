package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostTemplateDataPacket(BlockPos hostPos, String station, String eventId,
                                              String template, Component notice)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostTemplateDataPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_template_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostTemplateDataPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 128);
                buf.writeUtf(packet.eventId(), 64);
                buf.writeUtf(packet.template(), 2048);
                ComponentSerialization.STREAM_CODEC.encode(buf, packet.notice());
            },
            buf -> new BroadcastHostTemplateDataPacket(
                buf.readBlockPos(), buf.readUtf(128), buf.readUtf(64),
                buf.readUtf(2048), ComponentSerialization.STREAM_CODEC.decode(buf)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostTemplateDataPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveTemplate(packet));
    }
}
