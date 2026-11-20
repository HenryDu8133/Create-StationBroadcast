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

public record BroadcastHostOpenPacket(BlockPos hostPos, List<SpeakerEntry> speakers,
                                      List<String> createStations, String remoteAudioUrl, boolean canConfigureRemoteAudio,
                                      String hostStationId, String hostChineseName,
                                      List<String> selectedStations, String selectedPresetToken,
                                      float masterVolume)
        implements CustomPacketPayload {

    private static final int MAX_SPEAKERS = 4096;
    private static final int MAX_STATIONS_PER_SPEAKER = 32;
    private static final int MAX_CREATE_STATIONS = 1024;
    private static final int MAX_SELECTED_STATIONS = 256;

    public static final Type<BroadcastHostOpenPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_open"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostOpenPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastHostOpenPacket::encode, BroadcastHostOpenPacket::decode);

    public BroadcastHostOpenPacket {
        speakers = List.copyOf(speakers);
        createStations = List.copyOf(createStations);
        selectedStations = List.copyOf(selectedStations);
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastHostOpenPacket packet) {
        buf.writeBlockPos(packet.hostPos());
        buf.writeUtf(packet.remoteAudioUrl(), 512);
        buf.writeBoolean(packet.canConfigureRemoteAudio());
        buf.writeUtf(packet.hostStationId(), 256);
        buf.writeUtf(packet.hostChineseName(), 256);
        buf.writeVarInt(packet.selectedStations().size());
        for (String station : packet.selectedStations())
            buf.writeUtf(station, 128);
        buf.writeUtf(packet.selectedPresetToken(), 256);
        buf.writeFloat(packet.masterVolume());
        buf.writeVarInt(packet.createStations().size());
        for (String station : packet.createStations())
            buf.writeUtf(station, 128);
        buf.writeVarInt(packet.speakers().size());
        for (SpeakerEntry entry : packet.speakers()) {
            buf.writeUtf(entry.dimension().toString(), 256);
            buf.writeBlockPos(entry.pos());
            buf.writeUtf(entry.customName() == null ? "" : entry.customName(), 256);
            buf.writeVarInt(entry.stations().size());
            for (String station : entry.stations())
                buf.writeUtf(station, 128);
            buf.writeBlockPos(entry.minCorner() == null ? entry.pos() : entry.minCorner());
            buf.writeBlockPos(entry.maxCorner() == null ? entry.pos() : entry.maxCorner());
            buf.writeBoolean(entry.isPlaying());
            buf.writeFloat(entry.volume());
        }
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
            BlockPos minCorner = buf.readBlockPos();
            BlockPos maxCorner = buf.readBlockPos();
            boolean isPlaying = buf.readBoolean();
            float volume = buf.readFloat();
            speakers.add(new SpeakerEntry(dimension, pos, customName, stations, minCorner, maxCorner, isPlaying, volume));
        }
        return new BroadcastHostOpenPacket(hostPos, speakers, createStations, remoteAudioUrl, canConfigureRemoteAudio,
            hostStationId, hostChineseName, selectedStations, selectedPresetToken, masterVolume);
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

    public record SpeakerEntry(ResourceLocation dimension, BlockPos pos, String customName, List<String> stations, BlockPos minCorner, BlockPos maxCorner, boolean isPlaying, float volume) {
        public SpeakerEntry {
            stations = List.copyOf(stations);
        }
    }
}
