package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSequencer;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record StopAnnouncementPacket() implements CustomPacketPayload {

    public static final Type<StopAnnouncementPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "stop_announcement"));

    public static final StreamCodec<ByteBuf, StopAnnouncementPacket> STREAM_CODEC =
        StreamCodec.unit(new StopAnnouncementPacket());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(final StopAnnouncementPacket payload, final IPayloadContext context) {
        context.enqueueWork(AnnouncementSequencer::stop);
    }
}
