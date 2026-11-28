package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSoundPlayer;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 -> 客户端：停止某只音箱上的指定播报。
 *
 * <p>玩家走出某只音箱的可听范围时只停这一只；{@code speakerPos} 为
 * {@link BlockPos#ZERO} 时表示停止该 session 的全部音箱。
 */
public record AnnouncementStopPacket(long session, BlockPos speakerPos) implements CustomPacketPayload {

    public static final Type<AnnouncementStopPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement_stop"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AnnouncementStopPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarLong(packet.session());
                buf.writeBlockPos(packet.speakerPos());
            },
            buf -> new AnnouncementStopPacket(buf.readVarLong(), buf.readBlockPos()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(AnnouncementStopPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.stopSession(packet.session(), packet.speakerPos()));
    }
}
