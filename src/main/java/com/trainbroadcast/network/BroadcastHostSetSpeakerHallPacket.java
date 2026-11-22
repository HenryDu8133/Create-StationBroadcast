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
 * 客户端 -> 服务端：在广播主机界面标记 / 取消某个音箱为「大厅音箱」。
 *
 * <p>大厅音箱只播放进近（进站预告）类播报，其它播报类型会自动跳过。
 */
public record BroadcastHostSetSpeakerHallPacket(BlockPos hostPos, ResourceLocation dimension,
                                                BlockPos speakerPos, boolean hall)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostSetSpeakerHallPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_set_speaker_hall"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSetSpeakerHallPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf((packet.dimension() == null
                    ? "minecraft:overworld" : packet.dimension().toString()), 256);
                buf.writeBlockPos(packet.speakerPos());
                buf.writeBoolean(packet.hall());
            },
            buf -> new BroadcastHostSetSpeakerHallPacket(
                buf.readBlockPos(),
                ResourceLocation.parse(buf.readUtf(256)),
                buf.readBlockPos(),
                buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSetSpeakerHallPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;

            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(
                player.server, packet.dimension(), packet.speakerPos());
            if (speaker == null) {
                UiToastPacket.show(player, "该音箱不在线，无法修改", true);
                return;
            }
            speaker.setHallSpeaker(packet.hall());
            if (speaker.getLevel() != null)
                speaker.getLevel().sendBlockUpdated(packet.speakerPos(),
                    speaker.getBlockState(), speaker.getBlockState(), 3);
            UiToastPacket.show(player,
                packet.hall() ? "已设为大厅音箱（仅播放进近提示）" : "已设为普通音箱", false);
        });
    }
}
