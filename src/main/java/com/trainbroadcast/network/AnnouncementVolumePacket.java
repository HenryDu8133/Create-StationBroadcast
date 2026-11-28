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
 * 服务端 -> 客户端：某只音箱的播报音量变化。
 *
 * <p>按 (session, 音箱坐标) 定位，因为一场播报可能同时在多只音箱上播放，
 * 客户端会为每只音箱各开一个定位声源。
 */
public record AnnouncementVolumePacket(long session, BlockPos speakerPos, float volume)
        implements CustomPacketPayload {

    public static final Type<AnnouncementVolumePacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement_volume"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AnnouncementVolumePacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarLong(packet.session());
                buf.writeBlockPos(packet.speakerPos());
                buf.writeFloat(packet.volume());
            },
            buf -> new AnnouncementVolumePacket(buf.readVarLong(), buf.readBlockPos(), buf.readFloat()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(AnnouncementVolumePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.updateVolume(
            packet.session(), packet.speakerPos(), packet.volume()));
    }
}
