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
            // 只接受该玩家真实在听（已登记追踪，或正处在对应音箱范围内）的会话，
            // 避免任意客户端伪造 session 打断全服广播
            if (!com.trainbroadcast.SpeakerEvents.hasTrackedSession(player.getUUID(), packet.session())
                    && !isListeningNearby(player, packet.session()))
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

    private static boolean isListeningNearby(ServerPlayer player, long session) {
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getPlaying(player.serverLevel())) {
            if (speaker.getActiveSession() != session)
                continue;
            if (speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) > 0.0F)
                return true;
        }
        return false;
    }
}
