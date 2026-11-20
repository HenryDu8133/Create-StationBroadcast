package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSoundPlayer;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 -> 客户端：播放过程中音量被调整，同步到正在播放的同一场播报。
 */
public record AnnouncementVolumePacket(long session, float volume) implements CustomPacketPayload {

    public static final Type<AnnouncementVolumePacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "announcement_volume"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AnnouncementVolumePacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarLong(packet.session());
                buf.writeFloat(packet.volume());
            },
            buf -> new AnnouncementVolumePacket(buf.readVarLong(), buf.readFloat()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(AnnouncementVolumePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.updateVolume(packet.session(), packet.volume()));
    }
}
