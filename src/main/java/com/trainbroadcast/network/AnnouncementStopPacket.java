package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSoundPlayer;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 -> 客户端：停止指定播报。玩家离开音箱范围时发送，
 * 再次进入范围时由服务端重新下发带进度的播放包，从原位置继续。
 */
public record AnnouncementStopPacket(long session) implements CustomPacketPayload {

    public static final Type<AnnouncementStopPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement_stop"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AnnouncementStopPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> buf.writeVarLong(packet.session()),
            buf -> new AnnouncementStopPacket(buf.readVarLong()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(AnnouncementStopPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.stopSession(packet.session()));
    }
}
