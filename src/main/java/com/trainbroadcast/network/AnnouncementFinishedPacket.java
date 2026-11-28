package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.block.SpeakerBlockEntity;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record AnnouncementFinishedPacket(long session) implements CustomPacketPayload {

    public static final Type<AnnouncementFinishedPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement_finished"));

    public static final StreamCodec<ByteBuf, AnnouncementFinishedPacket> STREAM_CODEC =
        StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, AnnouncementFinishedPacket::session,
            AnnouncementFinishedPacket::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(AnnouncementFinishedPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            com.trainbroadcast.SpeakerEvents.onSessionFinished(player.getUUID(), packet.session());
            if (com.trainbroadcast.SpeakerEvents.anyTracking(packet.session()))
                return;
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getLoadedSpeakers(player.server)) {
                if (speaker.getActiveSession() == packet.session())
                    speaker.clearActivePlayback();
            }
        });
    }
}
