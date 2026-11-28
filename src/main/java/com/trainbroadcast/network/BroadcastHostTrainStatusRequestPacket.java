package com.trainbroadcast.network;

import java.util.List;

import com.trainbroadcast.BroadcastLog;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.TrainStatusCollector;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 -> 服务端：请求广播主机的列车状态。
 */
public record BroadcastHostTrainStatusRequestPacket(BlockPos hostPos, boolean fullLog) implements CustomPacketPayload {

    public static final Type<BroadcastHostTrainStatusRequestPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_train_status_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostTrainStatusRequestPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeBoolean(packet.fullLog());
            },
            buf -> new BroadcastHostTrainStatusRequestPacket(buf.readBlockPos(), buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostTrainStatusRequestPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos()))
                return;
            ServerLevel level = player.serverLevel();
            BlockEntity blockEntity = player.level().getBlockEntity(packet.hostPos());
            String stationId;
            if (blockEntity instanceof BroadcastHostBlockEntity host)
                stationId = host.getStationId();
            else if (blockEntity instanceof com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity console)
                stationId = console.getStationId();
            else
                return;

            // 受管站点只扫描一次，列车状态与“正在播放”共用，避免同一请求重复遍历全部线路
            List<String> managed = TrainStatusCollector.managedStationsFor(player.server, stationId);
            boolean hasStation = stationId != null && !stationId.isBlank();
            List<TrainStatusCollector.Row> collected = hasStation
                ? TrainStatusCollector.collect(player.server, level, managed)
                : List.of();
            List<BroadcastHostTrainStatusPacket.TrainRow> rows = collected.stream()
                    .map(row -> new BroadcastHostTrainStatusPacket.TrainRow(
                        row.name(), row.state(), row.route(), row.etaSeconds(),
                        row.delaySeconds(), row.distance(), row.anomaly(), row.delayReason(),
                        row.category(), row.line(), row.fromStation(), row.toStation(),
                        row.terminal(), row.platform(), row.arrivalClock(), row.departureClock(),
                        row.changeNote()))
                    .toList();
            // 日志页才下发完整 200 条；普通轮询只带最近 12 条，避免每 0.5 秒传大包
            // 只显示当前站点范围内的播报记录
            List<String> log = BroadcastLog.recent(packet.fullLog() ? 200 : 12, stationId);
            String nowPlaying = TrainStatusCollector.currentPlaying(level, managed);
            PacketDistributor.sendToPlayer(player, new BroadcastHostTrainStatusPacket(
                packet.hostPos(), rows, log, nowPlaying));
        });
    }
}
