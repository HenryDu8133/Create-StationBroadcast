package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostConfigDataPacket(BlockPos hostPos, String stationId, String chineseName,
                                            String sourceUrl, List<String> selectedStations,
                                            String selectedPresetToken, Component notice)
        implements CustomPacketPayload {

    private static final int MAX_SELECTED_STATIONS = 64;

    public static final Type<BroadcastHostConfigDataPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_config_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostConfigDataPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.stationId(), 256);
                buf.writeUtf(packet.chineseName(), 256);
                buf.writeUtf(packet.sourceUrl(), 512);
                buf.writeVarInt(packet.selectedStations().size());
                for (String station : packet.selectedStations())
                    buf.writeUtf(station, 128);
                buf.writeUtf(packet.selectedPresetToken(), 256);
                ComponentSerialization.STREAM_CODEC.encode(buf, packet.notice());
            },
            buf -> {
                BlockPos hostPos = buf.readBlockPos();
                String stationId = buf.readUtf(256);
                String chineseName = buf.readUtf(256);
                String sourceUrl = buf.readUtf(512);
                int count = Math.max(0, Math.min(buf.readVarInt(), MAX_SELECTED_STATIONS));
                List<String> selectedStations = new ArrayList<>(count);
                for (int i = 0; i < count; i++)
                    selectedStations.add(buf.readUtf(128));
                String selectedPresetToken = buf.readUtf(256);
                Component notice = ComponentSerialization.STREAM_CODEC.decode(buf);
                return new BroadcastHostConfigDataPacket(
                    hostPos, stationId, chineseName, sourceUrl, selectedStations, selectedPresetToken, notice);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostConfigDataPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveHostConfig(packet));
    }
}
