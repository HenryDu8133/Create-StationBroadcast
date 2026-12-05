package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostSaveTemplatePacket(BlockPos hostPos, String station, String eventId,
                                              String template)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostSaveTemplatePacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_save_template"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSaveTemplatePacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 128);
                buf.writeUtf(packet.eventId(), 64);
                buf.writeUtf(packet.template(), 2048);
            },
            buf -> new BroadcastHostSaveTemplatePacket(
                buf.readBlockPos(), buf.readUtf(128), buf.readUtf(64), buf.readUtf(2048)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSaveTemplatePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)
                    || !BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;
            if (BroadcastHostPacketSupport.isThrottled(player, "save_template", 500L)) {
                UiToastPacket.show(player, net.minecraft.network.chat.Component.translatable(
                    "create_stationbroadcast.toast.save_too_frequent"), true);
                return;
            }
            String station = BroadcastHostPacketSupport.validateStation(packet.station());
            AnnouncementType type = BroadcastHostPacketSupport.parseEvent(packet.eventId());
            if (station == null || type == null)
                return;

            boolean saved = TemplateManager.INSTANCE.saveStationTemplate(station, type, packet.template());
            net.minecraft.network.chat.Component notice = saved
                ? net.minecraft.network.chat.Component.translatable(
                    "create_stationbroadcast.host.notice.template_saved", station)
                : net.minecraft.network.chat.Component.translatable(
                    "create_stationbroadcast.host.notice.template_failed");
            PacketDistributor.sendToPlayer(player, new BroadcastHostTemplateDataPacket(
                packet.hostPos(), station, type.id(), packet.template(), notice));
        });
    }
}
