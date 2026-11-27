package com.trainbroadcast.network;

import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.SpeakerBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 -> 服务端：在广播主机「拓补图」页启用或停用某只音箱。
 *
 * <p>停用的音箱会保存状态，之后所有播报都不会再触发它。
 */
public record BroadcastHostSetSpeakerEnabledPacket(BlockPos hostPos, ResourceLocation dimension,
                                                   BlockPos speakerPos, boolean enabled)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostSetSpeakerEnabledPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_set_speaker_enabled"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSetSpeakerEnabledPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeResourceLocation(packet.dimension());
                buf.writeBlockPos(packet.speakerPos());
                buf.writeBoolean(packet.enabled());
            },
            buf -> new BroadcastHostSetSpeakerEnabledPacket(
                buf.readBlockPos(), buf.readResourceLocation(), buf.readBlockPos(), buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSetSpeakerEnabledPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;

            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(
                player.server, packet.dimension(), packet.speakerPos());
            if (speaker == null)
                return;
            speaker.setMuted(!packet.enabled());
            if (speaker.getLevel() != null)
                speaker.getLevel().sendBlockUpdated(
                    speaker.getBlockPos(), speaker.getBlockState(), speaker.getBlockState(), 3);
        });
    }
}
