package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 -> 服务端：调整广播主机音量。
 *
 * <p>{@code speakerPos} 为 {@code null} 时表示主机总音量，否则是单个音箱的音量。
 */
public record BroadcastHostSetVolumePacket(BlockPos hostPos, BlockPos speakerPos, float volume)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostSetVolumePacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_set_volume"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSetVolumePacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeBoolean(packet.speakerPos() != null);
                if (packet.speakerPos() != null)
                    buf.writeBlockPos(packet.speakerPos());
                buf.writeFloat(packet.volume());
            },
            buf -> new BroadcastHostSetVolumePacket(
                buf.readBlockPos(),
                buf.readBoolean() ? buf.readBlockPos() : null,
                buf.readFloat()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSetVolumePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;

            float volume = Math.max(0.0F, Math.min(2.0F, packet.volume()));
            net.minecraft.server.level.ServerLevel level = player.serverLevel();
            if (packet.speakerPos() == null) {
                BlockEntity host = player.level().getBlockEntity(packet.hostPos());
                if (!(host instanceof BroadcastHostBlockEntity be))
                    return;
                be.setMasterVolume(volume);
                // 总音量直接作用于最终音频：刷新本主机所管理音箱的有效音量并推送
                float base = com.trainbroadcast.TrainBroadcastConfig.VOLUME.get().floatValue() * volume;
                String stationId = be.getStationId();
                String filter = stationId == null ? "" : stationId.toLowerCase(java.util.Locale.ROOT);
                for (SpeakerBlockEntity speaker : com.trainbroadcast.SpeakerRegistry.getAllLoaded(level)) {
                    if (!speaker.isPlayingAudio())
                        continue;
                    if (!filter.isBlank() && speaker.getBoundStations().stream()
                            .noneMatch(station -> station.toLowerCase(java.util.Locale.ROOT).contains(filter)))
                        continue;
                    float active = base * speaker.getVolume();
                    speaker.setActiveVolume(active);
                    com.trainbroadcast.SpeakerEvents.pushVolume(speaker, active);
                }
                return;
            }

            BlockEntity blockEntity = player.level().getBlockEntity(packet.speakerPos());
            if (!(blockEntity instanceof SpeakerBlockEntity speaker))
                return;
            speaker.setVolume(volume);
            if (!speaker.isPlayingAudio())
                return;

            float master = 1.0F;
            BlockEntity host = player.level().getBlockEntity(packet.hostPos());
            if (host instanceof BroadcastHostBlockEntity hostBe)
                master = hostBe.getMasterVolume();
            float active = com.trainbroadcast.TrainBroadcastConfig.VOLUME.get().floatValue() * master * volume;
            speaker.setActiveVolume(active);
            com.trainbroadcast.SpeakerEvents.pushVolume(speaker, active);
        });
    }
}
