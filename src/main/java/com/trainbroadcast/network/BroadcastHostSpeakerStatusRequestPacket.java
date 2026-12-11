package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostSpeakerStatusRequestPacket() implements CustomPacketPayload {

    public static final Type<BroadcastHostSpeakerStatusRequestPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_speaker_status_request"));

    public static final StreamCodec<ByteBuf, BroadcastHostSpeakerStatusRequestPacket> STREAM_CODEC =
        StreamCodec.unit(new BroadcastHostSpeakerStatusRequestPacket());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSpeakerStatusRequestPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof net.minecraft.server.level.ServerPlayer player))
                return;
            if (BroadcastHostPacketSupport.isThrottled(player, "speaker_status", 250L))
                return;
            java.util.List<net.minecraft.core.BlockPos> playing = new java.util.ArrayList<>();
            for (var speaker : com.trainbroadcast.SpeakerRegistry.getLoadedSpeakers(player.server)) {
                if (speaker.isMuted())
                    continue;
                if (speaker.isPlayingAudio() || speaker.isBgmPlaying())
                    playing.add(speaker.getBlockPos());
            }
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
                new BroadcastHostSpeakerStatusPacket(playing));
        });
    }
}
