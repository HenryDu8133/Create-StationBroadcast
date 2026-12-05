package com.trainbroadcast.network;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.BroadcastConsoleBlock;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleBindPacket(BlockPos consolePos, String stationId, String chineseName)
        implements CustomPacketPayload {

    public static final Type<BroadcastConsoleBindPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_bind"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleBindPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.consolePos());
                buf.writeUtf(packet.stationId(), 64);
                buf.writeUtf(packet.chineseName(), 64);
            },
            buf -> new BroadcastConsoleBindPacket(buf.readBlockPos(), buf.readUtf(64), buf.readUtf(64)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleBindPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.consolePos()))
                return;
            if (!player.level().getBlockState(packet.consolePos()).is(ModBlocks.BROADCAST_CONSOLE.get()))
                return;
            if (!(player.level().getBlockEntity(packet.consolePos()) instanceof BroadcastConsoleBlockEntity console))
                return;

            String stationId = BroadcastHostPacketSupport.validateStation(packet.stationId());
            if (stationId == null) {
                UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.station_id_required"), true);
                return;
            }
            String chineseName = packet.chineseName() == null ? "" : packet.chineseName().trim();
            console.setStationId(stationId);
            console.setChineseName(chineseName);
            console.setChanged();
            player.level().sendBlockUpdated(packet.consolePos(), console.getBlockState(),
                console.getBlockState(), 3);
            BroadcastConsoleBlock.sendOpen(player, packet.consolePos());
        });
    }
}
