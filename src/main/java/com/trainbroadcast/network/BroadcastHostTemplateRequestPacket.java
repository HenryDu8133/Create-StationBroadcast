package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.PacketDistributor;

public record BroadcastHostTemplateRequestPacket(BlockPos hostPos, String station, String eventId)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostTemplateRequestPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_template_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostTemplateRequestPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 128);
                buf.writeUtf(packet.eventId(), 64);
            },
            buf -> new BroadcastHostTemplateRequestPacket(
                buf.readBlockPos(), buf.readUtf(128), buf.readUtf(64)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostTemplateRequestPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)
                    || !BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;
            String station = BroadcastHostPacketSupport.validateStation(packet.station());
            AnnouncementType type = BroadcastHostPacketSupport.parseEvent(packet.eventId());
            if (station == null || type == null)
                return;
            String template = TemplateManager.INSTANCE.resolveTemplate(station, type);
            PacketDistributor.sendToPlayer(player, new BroadcastHostTemplateDataPacket(
                packet.hostPos(), station, type.id(), template == null ? "" : template, Component.empty()));
        });
    }
}
