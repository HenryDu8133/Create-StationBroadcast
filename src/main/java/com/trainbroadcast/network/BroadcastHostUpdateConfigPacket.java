package com.trainbroadcast.network;

import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostUpdateConfigPacket(BlockPos pos, String stationId, String chineseName) implements CustomPacketPayload {

    public static final Type<BroadcastHostUpdateConfigPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_update_config"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostUpdateConfigPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastHostUpdateConfigPacket::encode, BroadcastHostUpdateConfigPacket::decode);

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastHostUpdateConfigPacket packet) {
        buf.writeBlockPos(packet.pos());
        buf.writeUtf(packet.stationId(), 256);
        buf.writeUtf(packet.chineseName(), 256);
    }

    private static BroadcastHostUpdateConfigPacket decode(RegistryFriendlyByteBuf buf) {
        return new BroadcastHostUpdateConfigPacket(buf.readBlockPos(), buf.readUtf(256), buf.readUtf(256));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostUpdateConfigPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player == null) return;
            Level level = player.level();
            if (level == null || !level.isLoaded(packet.pos())) return;
            
            BlockEntity be = level.getBlockEntity(packet.pos());
            if (be instanceof BroadcastHostBlockEntity hostBe) {
                BroadcastHostProfileManager.AppliedProfile applied =
                    BroadcastHostProfileManager.INSTANCE.applyProfileToHost(
                        player.getServer(), hostBe, packet.stationId(), packet.chineseName());
                level.sendBlockUpdated(packet.pos(), be.getBlockState(), be.getBlockState(), 3);
                PacketDistributor.sendToPlayer((net.minecraft.server.level.ServerPlayer) player,
                    new BroadcastHostConfigDataPacket(
                        packet.pos(),
                        applied.stationId,
                        applied.chineseName,
                        applied.reusedExistingProfile ? "已读取同编号主机配置并同步到音箱" : "配置已保存到站点配置文件"));
            }
        });
    }
}
