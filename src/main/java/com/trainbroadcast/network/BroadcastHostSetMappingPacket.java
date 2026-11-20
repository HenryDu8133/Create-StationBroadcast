package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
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
 * 客户端 -> 服务端：设置「站点 -> 音频 token」映射（空 token 表示清除）。
 */
public record BroadcastHostSetMappingPacket(BlockPos hostPos, String station, String token)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostSetMappingPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_set_mapping"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSetMappingPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 256);
                buf.writeUtf(packet.token() == null ? "" : packet.token(), 256);
            },
            buf -> new BroadcastHostSetMappingPacket(
                buf.readBlockPos(), buf.readUtf(256), buf.readUtf(256)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSetMappingPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;
            BlockEntity blockEntity = player.level().getBlockEntity(packet.hostPos());
            if (!(blockEntity instanceof BroadcastHostBlockEntity host))
                return;
            host.setStationToken(packet.station(), packet.token());
            player.level().sendBlockUpdated(packet.hostPos(), host.getBlockState(), host.getBlockState(), 3);
        });
    }
}
