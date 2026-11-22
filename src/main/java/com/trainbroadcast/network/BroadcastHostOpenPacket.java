package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.trainbroadcast.TrainBroadcast;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostOpenPacket(BlockPos hostPos, List<SpeakerEntry> speakers,
                                      List<ConsoleEntry> consoles,
                                      List<String> createStations, String remoteAudioUrl, boolean canConfigureRemoteAudio,
                                      String hostStationId, String hostChineseName,
                                      List<String> selectedStations, String selectedPresetToken,
                                      float masterVolume, Map<String, String> stationTokens)
        implements CustomPacketPayload {

    private static final int MAX_SPEAKERS = 4096;
    private static final int MAX_CONSOLES = 256;
    private static final int MAX_STATIONS_PER_SPEAKER = 32;
    private static final int MAX_CREATE_STATIONS = 1024;
    private static final int MAX_SELECTED_STATIONS = 256;
    private static final int MAX_TOKEN_MAPPINGS = 512;

    public static final Type<BroadcastHostOpenPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_open"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostOpenPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastHostOpenPacket::encode, BroadcastHostOpenPacket::decode);

    public BroadcastHostOpenPacket {
        speakers = List.copyOf(speakers);
        consoles = List.copyOf(consoles);
        createStations = List.copyOf(createStations);
        selectedStations = List.copyOf(selectedStations);
        stationTokens = Map.copyOf(stationTokens);
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastHostOpenPacket packet) {
        buf.writeBlockPos(packet.hostPos());
        buf.writeUtf(safe(packet.remoteAudioUrl(), 512), 512);
        buf.writeBoolean(packet.canConfigureRemoteAudio());
        buf.writeUtf(safe(packet.hostStationId(), 256), 256);
        buf.writeUtf(safe(packet.hostChineseName(), 256), 256);
        buf.writeVarInt(packet.selectedStations().size());
        for (String station : packet.selectedStations())
            buf.writeUtf(safe(station, 128), 128);
        buf.writeUtf(safe(packet.selectedPresetToken(), 256), 256);
        buf.writeFloat(packet.masterVolume());
        buf.writeVarInt(packet.stationTokens().size());
        for (Map.Entry<String, String> entry : packet.stationTokens().entrySet()) {
            buf.writeUtf(safe(entry.getKey(), 256), 256);
            buf.writeUtf(safe(entry.getValue(), 256), 256);
        }
        buf.writeVarInt(packet.createStations().size());
        for (String station : packet.createStations())
            buf.writeUtf(safe(station, 128), 128);
        buf.writeVarInt(packet.speakers().size());
        for (SpeakerEntry entry : packet.speakers()) {
            buf.writeUtf(entry.dimension() == null ? "minecraft:overworld" : entry.dimension().toString(), 256);
            buf.writeBlockPos(entry.pos());
            buf.writeUtf(safe(entry.customName(), 256), 256);
            buf.writeVarInt(entry.stations().size());
            for (String station : entry.stations())
                buf.writeUtf(safe(station, 128), 128);
            buf.writeBoolean(entry.isPlaying());
            buf.writeFloat(entry.volume());
            buf.writeBoolean(entry.hallSpeaker());
        }
        buf.writeVarInt(packet.consoles().size());
        for (ConsoleEntry entry : packet.consoles()) {
            buf.writeUtf(entry.dimension() == null ? "minecraft:overworld" : entry.dimension().toString(), 256);
            buf.writeBlockPos(entry.pos());
            buf.writeUtf(safe(entry.stationId(), 64), 64);
            buf.writeUtf(safe(entry.chineseName(), 64), 64);
        }
    }

    /** 编码兜底：字段可能为 null，或超长导致 writeUtf 抛异常断线。 */
    private static String safe(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static BroadcastHostOpenPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos hostPos = buf.readBlockPos();
        String remoteAudioUrl = buf.readUtf(512);
        boolean canConfigureRemoteAudio = buf.readBoolean();
        String hostStationId = buf.readUtf(256);
        String hostChineseName = buf.readUtf(256);
        int selectedStationCount = readCount(buf, MAX_SELECTED_STATIONS, "selected-station");
        List<String> selectedStations = new ArrayList<>(selectedStationCount);
        for (int i = 0; i < selectedStationCount; i++)
            selectedStations.add(buf.readUtf(128));
        String selectedPresetToken = buf.readUtf(256);
        float masterVolume = buf.readFloat();
        int mappingCount = readCount(buf, MAX_TOKEN_MAPPINGS, "token-mapping");
        Map<String, String> stationTokens = new LinkedHashMap<>(mappingCount);
        for (int i = 0; i < mappingCount; i++)
            stationTokens.put(buf.readUtf(256), buf.readUtf(256));
        int createStationCount = readCount(buf, MAX_CREATE_STATIONS, "create-station");
        List<String> createStations = new ArrayList<>(createStationCount);
        for (int i = 0; i < createStationCount; i++)
            createStations.add(buf.readUtf(128));
        int speakerCount = readCount(buf, MAX_SPEAKERS, "speaker");
        List<SpeakerEntry> speakers = new ArrayList<>(speakerCount);
        for (int i = 0; i < speakerCount; i++) {
            ResourceLocation dimension = ResourceLocation.parse(buf.readUtf(256));
            BlockPos pos = buf.readBlockPos();
            String customName = buf.readUtf(256);
            int stationCount = readCount(buf, MAX_STATIONS_PER_SPEAKER, "station");
            List<String> stations = new ArrayList<>(stationCount);
            for (int j = 0; j < stationCount; j++)
                stations.add(buf.readUtf(128));
            boolean isPlaying = buf.readBoolean();
            float volume = buf.readFloat();
            boolean hallSpeaker = buf.readBoolean();
            speakers.add(new SpeakerEntry(dimension, pos, customName, stations, isPlaying, volume, hallSpeaker));
        }
        int consoleCount = readCount(buf, MAX_CONSOLES, "console");
        List<ConsoleEntry> consoles = new ArrayList<>(consoleCount);
        for (int i = 0; i < consoleCount; i++) {
            ResourceLocation dimension = ResourceLocation.parse(buf.readUtf(256));
            BlockPos pos = buf.readBlockPos();
            String stationId = buf.readUtf(64);
            String chineseName = buf.readUtf(64);
            consoles.add(new ConsoleEntry(dimension, pos, stationId, chineseName));
        }
        return new BroadcastHostOpenPacket(hostPos, speakers, consoles, createStations, remoteAudioUrl,
            canConfigureRemoteAudio, hostStationId, hostChineseName, selectedStations, selectedPresetToken,
            masterVolume, stationTokens);
    }

    private static int readCount(RegistryFriendlyByteBuf buf, int max, String kind) {
        int count = buf.readVarInt();
        if (count < 0 || count > max)
            throw new DecoderException("Invalid broadcast host " + kind + " count: " + count);
        return count;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostOpenPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.open(packet));
    }

    public record SpeakerEntry(ResourceLocation dimension, BlockPos pos, String customName, List<String> stations,
                               boolean isPlaying, float volume, boolean hallSpeaker) {
        public SpeakerEntry {
            stations = List.copyOf(stations);
        }
    }

    public record ConsoleEntry(ResourceLocation dimension, BlockPos pos, String stationId, String chineseName) {
    }
}
