package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.TrainBroadcast;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostTrainStatusPacket(BlockPos hostPos, List<TrainRow> rows,
                                             List<Component> log, String nowPlaying)
        implements CustomPacketPayload {

    private static final int MAX_ROWS = 64;
    private static final int MAX_LOG = 200;

    public static final Type<BroadcastHostTrainStatusPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_train_status"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostTrainStatusPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeVarInt(packet.rows().size());
                for (TrainRow row : packet.rows()) {
                    buf.writeUtf(safe(row.name(), 128), 128);
                    buf.writeUtf(safe(row.state(), 64), 64);
                    buf.writeUtf(safe(row.route(), 256), 256);
                    buf.writeVarInt(row.etaSeconds());
                    buf.writeVarInt(row.delaySeconds());
                    buf.writeVarInt(row.distance());
                    buf.writeBoolean(row.anomaly());
                    buf.writeUtf(safe(row.delayReason(), 128), 128);
                    buf.writeUtf(safe(row.category(), 128), 128);
                    buf.writeUtf(safe(row.line(), 128), 128);
                    buf.writeUtf(safe(row.fromStation(), 256), 256);
                    buf.writeUtf(safe(row.toStation(), 256), 256);
                    buf.writeUtf(safe(row.terminal(), 256), 256);
                    buf.writeUtf(safe(row.platform(), 64), 64);
                    buf.writeUtf(safe(row.arrivalClock(), 16), 16);
                    buf.writeUtf(safe(row.departureClock(), 16), 16);
                    buf.writeUtf(safe(row.changeNote(), 128), 128);
                }
                buf.writeVarInt(packet.log().size());
                for (Component line : packet.log())
                    ComponentSerialization.STREAM_CODEC.encode(buf, line);
                buf.writeUtf(safe(packet.nowPlaying(), 256), 256);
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
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean(),
                        buf.readUtf(128), buf.readUtf(128), buf.readUtf(128), buf.readUtf(256),
                        buf.readUtf(256), buf.readUtf(256), buf.readUtf(64), buf.readUtf(16),
                        buf.readUtf(16), buf.readUtf(128)));
                }
                int logCount = buf.readVarInt();
                if (logCount < 0 || logCount > MAX_LOG)
                    throw new DecoderException("Invalid broadcast log count: " + logCount);
                List<Component> log = new ArrayList<>(logCount);
                for (int i = 0; i < logCount; i++)
                    log.add(ComponentSerialization.STREAM_CODEC.decode(buf));
                return new BroadcastHostTrainStatusPacket(hostPos, rows, log, buf.readUtf(256));
            });

    public BroadcastHostTrainStatusPacket {
        rows = List.copyOf(rows);
        log = List.copyOf(log);
    }

    private static String safe(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public record TrainRow(String name, String state, String route,
                           int etaSeconds, int delaySeconds, int distance, boolean anomaly,
                           String delayReason,
                           String category, String line, String fromStation, String toStation,
                           String terminal, String platform, String arrivalClock,
                           String departureClock, String changeNote) {
    }

    public static void handle(BroadcastHostTrainStatusPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (net.minecraft.client.Minecraft.getInstance().screen
                    instanceof com.trainbroadcast.client.BroadcastConsoleScreen console) {
                console.receiveTrainStatus(packet);
                return;
            }
            com.trainbroadcast.client.BroadcastHostScreen.receiveTrainStatus(packet);
        });
    }
}
