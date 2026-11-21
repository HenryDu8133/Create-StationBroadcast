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
 * 服务端 -> 客户端：打开广播控制台并下发该站点的监控数据。
 */
public record BroadcastConsoleOpenPacket(BlockPos consolePos, String stationId, String chineseName,
                                         List<String> coveredStations, List<String> lines,
                                         List<String> presets, List<String> beepTokens,
                                         List<String> delayReasons, List<String> platforms,
                                         int speakerCount) implements CustomPacketPayload {

    private static final int MAX_STATIONS = 512;
    private static final int MAX_LINES = 128;
    private static final int MAX_PRESETS = 4096;

    public static final Type<BroadcastConsoleOpenPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_open"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleOpenPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastConsoleOpenPacket::encode, BroadcastConsoleOpenPacket::decode);

    public BroadcastConsoleOpenPacket {
        coveredStations = List.copyOf(coveredStations);
        lines = List.copyOf(lines);
        presets = List.copyOf(presets);
        beepTokens = List.copyOf(beepTokens);
        delayReasons = List.copyOf(delayReasons);
        platforms = List.copyOf(platforms);
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastConsoleOpenPacket packet) {
        buf.writeBlockPos(packet.consolePos());
        buf.writeUtf(safe(packet.stationId(), 64), 64);
        buf.writeUtf(safe(packet.chineseName(), 64), 64);
        buf.writeVarInt(packet.coveredStations().size());
        for (String station : packet.coveredStations())
            buf.writeUtf(safe(station, 128), 128);
        buf.writeVarInt(packet.lines().size());
        for (String line : packet.lines())
            buf.writeUtf(safe(line, 128), 128);
        buf.writeVarInt(packet.presets().size());
        for (String token : packet.presets())
            buf.writeUtf(safe(token, 256), 256);
        buf.writeVarInt(packet.beepTokens().size());
        for (String token : packet.beepTokens())
            buf.writeUtf(safe(token, 256), 256);
        buf.writeVarInt(packet.delayReasons().size());
        for (String reason : packet.delayReasons())
            buf.writeUtf(safe(reason, 64), 64);
        buf.writeVarInt(packet.platforms().size());
        for (String platform : packet.platforms())
            buf.writeUtf(safe(platform, 16), 16);
        buf.writeVarInt(packet.speakerCount());
    }

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static BroadcastConsoleOpenPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        String stationId = buf.readUtf(64);
        String chineseName = buf.readUtf(64);
        int stationCount = readCount(buf, MAX_STATIONS, "station");
        List<String> stations = new ArrayList<>(stationCount);
        for (int i = 0; i < stationCount; i++)
            stations.add(buf.readUtf(128));
        int lineCount = readCount(buf, MAX_LINES, "line");
        List<String> lines = new ArrayList<>(lineCount);
        for (int i = 0; i < lineCount; i++)
            lines.add(buf.readUtf(128));
        int presetCount = readCount(buf, MAX_PRESETS, "preset");
        List<String> presets = new ArrayList<>(presetCount);
        for (int i = 0; i < presetCount; i++)
            presets.add(buf.readUtf(256));
        int beepCount = readCount(buf, MAX_PRESETS, "beep");
        List<String> beeps = new ArrayList<>(beepCount);
        for (int i = 0; i < beepCount; i++)
            beeps.add(buf.readUtf(256));
        int reasonCount = readCount(buf, MAX_LINES, "reason");
        List<String> reasons = new ArrayList<>(reasonCount);
        for (int i = 0; i < reasonCount; i++)
            reasons.add(buf.readUtf(64));
        int platformCount = readCount(buf, MAX_LINES, "platform");
        List<String> platforms = new ArrayList<>(platformCount);
        for (int i = 0; i < platformCount; i++)
            platforms.add(buf.readUtf(16));
        return new BroadcastConsoleOpenPacket(pos, stationId, chineseName, stations, lines, presets,
            beeps, reasons, platforms, buf.readVarInt());
    }

    private static int readCount(RegistryFriendlyByteBuf buf, int max, String kind) {
        int count = buf.readVarInt();
        if (count < 0 || count > max)
            throw new DecoderException("Invalid broadcast console " + kind + " count: " + count);
        return count;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleOpenPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastConsoleScreen.open(packet));
    }
}
