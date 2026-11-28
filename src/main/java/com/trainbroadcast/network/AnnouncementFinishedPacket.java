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

/**
 * 客户端 -> 服务端：某次播报在本客户端已经播放完毕。
 * 服务端据此清理对应音箱的“正在播放”状态，使拓扑图状态与真实播放同步。
 */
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
            // 先移除本玩家的收听记录；若还有其他玩家在听同一场播报，
            // 绝不能清空音箱状态（否则别人会被中途掐掉）。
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
