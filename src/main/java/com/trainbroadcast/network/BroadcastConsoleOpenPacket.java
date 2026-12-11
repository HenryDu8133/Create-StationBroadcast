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

public record BroadcastConsoleOpenPacket(BlockPos consolePos, String stationId, String chineseName,
                                         List<String> coveredStations, List<String> lines,
                                         List<String> presets, List<String> beepTokens,
                                         List<String> delayReasons, List<String> platforms,
                                         int speakerCount,
                                         boolean autoPlayEnabled, int autoPlayIntervalSeconds,
                                         List<AutoPlayEntry> autoPlayEntries,
                                         boolean bgmEnabled, int bgmMode, int bgmDuckPercent,
                                         List<BgmEntry> bgmEntries, List<String> musicTokens)
        implements CustomPacketPayload {

    private static final int MAX_STATIONS = 512;
    private static final int MAX_LINES = 128;
    private static final int MAX_PRESETS = 4096;
    private static final int MAX_AUTO_PLAY_ENTRIES = 128;
    private static final int MAX_AUTO_PLAY_REGIONS = 64;
    private static final int MAX_BGM_ENTRIES = 128;
    private static final int MAX_MUSIC_TOKENS = 8192;

    public record AutoPlayEntry(String token, String promptToken, List<String> regions, boolean enabled) {
        public AutoPlayEntry {
            token = token == null ? "" : token;
            promptToken = promptToken == null ? "" : promptToken;
            regions = regions == null ? List.of() : List.copyOf(regions);
        }
    }

    public record BgmEntry(String token, int volumePercent, boolean enabled) {
        public BgmEntry {
            token = token == null ? "" : token;
        }
    }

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
        autoPlayEntries = List.copyOf(autoPlayEntries);
        bgmEntries = List.copyOf(bgmEntries);
        musicTokens = List.copyOf(musicTokens);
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
        buf.writeBoolean(packet.autoPlayEnabled());
        buf.writeVarInt(packet.autoPlayIntervalSeconds());
        buf.writeVarInt(packet.autoPlayEntries().size());
        for (AutoPlayEntry entry : packet.autoPlayEntries()) {
            buf.writeUtf(safe(entry.token(), 256), 256);
            buf.writeUtf(safe(entry.promptToken(), 256), 256);
            buf.writeBoolean(entry.enabled());
            buf.writeVarInt(entry.regions().size());
            for (String region : entry.regions())
                buf.writeUtf(safe(region, 128), 128);
        }
        buf.writeBoolean(packet.bgmEnabled());
        buf.writeVarInt(packet.bgmMode());
        buf.writeVarInt(packet.bgmDuckPercent());
        buf.writeVarInt(packet.bgmEntries().size());
        for (BgmEntry entry : packet.bgmEntries()) {
            buf.writeUtf(safe(entry.token(), 256), 256);
            buf.writeVarInt(entry.volumePercent());
            buf.writeBoolean(entry.enabled());
        }
        buf.writeVarInt(packet.musicTokens().size());
        for (String token : packet.musicTokens())
            buf.writeUtf(safe(token, 256), 256);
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
        int speakerCount = buf.readVarInt();
        boolean autoPlayEnabled = buf.readBoolean();
        int autoPlayInterval = buf.readVarInt();
        int autoPlayCount = readCount(buf, MAX_AUTO_PLAY_ENTRIES, "auto-play");
        List<AutoPlayEntry> autoPlayEntries = new ArrayList<>(autoPlayCount);
        for (int i = 0; i < autoPlayCount; i++) {
            String token = buf.readUtf(256);
            String promptToken = buf.readUtf(256);
            boolean enabled = buf.readBoolean();
            int regionCount = readCount(buf, MAX_AUTO_PLAY_REGIONS, "auto-play region");
            List<String> regions = new ArrayList<>(regionCount);
            for (int j = 0; j < regionCount; j++)
                regions.add(buf.readUtf(128));
            autoPlayEntries.add(new AutoPlayEntry(token, promptToken, regions, enabled));
        }
        boolean bgmEnabled = buf.readBoolean();
        int bgmMode = buf.readVarInt();
        int bgmDuckPercent = buf.readVarInt();
        int bgmCount = readCount(buf, MAX_BGM_ENTRIES, "bgm");
        List<BgmEntry> bgmEntries = new ArrayList<>(bgmCount);
        for (int i = 0; i < bgmCount; i++) {
            String token = buf.readUtf(256);
            int volumePercent = buf.readVarInt();
            boolean enabled = buf.readBoolean();
            bgmEntries.add(new BgmEntry(token, volumePercent, enabled));
        }
        int musicCount = readCount(buf, MAX_MUSIC_TOKENS, "music");
        List<String> musicTokens = new ArrayList<>(musicCount);
        for (int i = 0; i < musicCount; i++)
            musicTokens.add(buf.readUtf(256));
        return new BroadcastConsoleOpenPacket(pos, stationId, chineseName, stations, lines, presets,
            beeps, reasons, platforms, speakerCount, autoPlayEnabled, autoPlayInterval, autoPlayEntries,
            bgmEnabled, bgmMode, bgmDuckPercent, bgmEntries, musicTokens);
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
