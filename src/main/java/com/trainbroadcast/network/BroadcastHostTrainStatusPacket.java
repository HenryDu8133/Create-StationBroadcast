package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.TrainBroadcast;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端 -> 客户端：广播主机「列车状态」页的数据（列车列表 + 最近播报记录）。
 */
public record BroadcastHostTrainStatusPacket(BlockPos hostPos, List<TrainRow> rows,
                                             List<String> log, String nowPlaying)
        implements CustomPacketPayload {

    private static final int MAX_ROWS = 64;
    private static final int MAX_LOG = 16;

    public static final Type<BroadcastHostTrainStatusPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_train_status"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostTrainStatusPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeVarInt(packet.rows().size());
                for (TrainRow row : packet.rows()) {
                    buf.writeUtf(row.name(), 128);
                    buf.writeUtf(row.state(), 64);
                    buf.writeUtf(row.route(), 256);
                    buf.writeVarInt(row.etaSeconds());
                    buf.writeVarInt(row.delaySeconds());
                    buf.writeVarInt(row.distance());
                    buf.writeBoolean(row.anomaly());
                }
                buf.writeVarInt(packet.log().size());
                for (String line : packet.log())
                    buf.writeUtf(line, 256);
                buf.writeUtf(packet.nowPlaying() == null ? "" : packet.nowPlaying(), 256);
            },
            buf -> {
                BlockPos hostPos = buf.readBlockPos();
                int rowCount = buf.readVarInt();
                if (rowCount < 0 || rowCount > MAX_ROWS)
                    throw new DecoderException("Invalid train row count: " + rowCount);
                List<TrainRow> rows = new ArrayList<>(rowCount);
                for (int i = 0; i < rowCount; i++) {
                    rows.add(new TrainRow(
                        buf.readUtf(128), buf.readUtf(64), buf.readUtf(256),
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean()));
                }
                int logCount = buf.readVarInt();
                if (logCount < 0 || logCount > MAX_LOG)
                    throw new DecoderException("Invalid broadcast log count: " + logCount);
                List<String> log = new ArrayList<>(logCount);
                for (int i = 0; i < logCount; i++)
                    log.add(buf.readUtf(256));
                return new BroadcastHostTrainStatusPacket(hostPos, rows, log, buf.readUtf(256));
            });

    public BroadcastHostTrainStatusPacket {
        rows = List.copyOf(rows);
        log = List.copyOf(log);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public record TrainRow(String name, String state, String route,
                           int etaSeconds, int delaySeconds, int distance, boolean anomaly) {
    }

    public static void handle(BroadcastHostTrainStatusPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveTrainStatus(packet));
    }
}
