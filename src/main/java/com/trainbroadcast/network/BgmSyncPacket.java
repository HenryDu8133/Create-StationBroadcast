package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.BgmController;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 服务端把大厅音箱的站内背景音乐状态推送给附近玩家。
 * <p>该包与播报（{@link PlayAnnouncementPacket}）走独立通道，互不抢占，
 * 因此播音期间可以只压低 BGM，而不中断它。</p>
 * <p>BGM 是一条站内持续播放的流：{@code elapsedSeconds} 表示该站当前流已播放的秒数，
 * 玩家进入区域时据此从当前进度接入，而不是从头重放，效果与广播的区域追踪一致。</p>
 */
public record BgmSyncPacket(String stationId, int mode, int duckPercent, float speakerVolume,
                            double x, double y, double z, float rangeRadius, float elapsedSeconds,
                            List<Entry> entries, Map<String, PlayAnnouncementPacket.AudioSource> audioSources)
        implements CustomPacketPayload {

    private static final int MAX_ENTRIES = 128;
    private static final int MAX_AUDIO_SOURCES = 512;

    public static final Type<BgmSyncPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "bgm_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BgmSyncPacket> STREAM_CODEC =
        StreamCodec.of(BgmSyncPacket::encode, BgmSyncPacket::decode);

    public BgmSyncPacket {
        stationId = stationId == null ? "" : stationId;
        if (elapsedSeconds < 0.0F || !Float.isFinite(elapsedSeconds))
            elapsedSeconds = 0.0F;
        entries = entries == null ? List.of() : List.copyOf(entries);
        audioSources = audioSources == null ? Map.of() : Map.copyOf(audioSources);
        if (audioSources.size() > MAX_AUDIO_SOURCES)
            throw new IllegalArgumentException("Too many BGM audio sources");
    }

    public record Entry(String token, int volumePercent) {
        public Entry {
            token = token == null ? "" : token;
        }
    }

    private static void encode(RegistryFriendlyByteBuf buf, BgmSyncPacket packet) {
        buf.writeUtf(safe(packet.stationId(), 64), 64);
        buf.writeVarInt(packet.mode());
        buf.writeVarInt(packet.duckPercent());
        buf.writeFloat(packet.speakerVolume());
        buf.writeDouble(packet.x());
        buf.writeDouble(packet.y());
        buf.writeDouble(packet.z());
        buf.writeFloat(packet.rangeRadius());
        buf.writeFloat(packet.elapsedSeconds());
        buf.writeVarInt(packet.entries().size());
        for (Entry entry : packet.entries()) {
            buf.writeUtf(safe(entry.token(), 256), 256);
            buf.writeVarInt(entry.volumePercent());
        }
        buf.writeVarInt(packet.audioSources().size());
        packet.audioSources().forEach((token, source) -> {
            buf.writeUtf(safe(token, 256), 256);
            buf.writeUtf(safe(source == null ? "" : source.url(), 2048), 2048);
            buf.writeUtf(safe(source == null ? "" : source.hash(), 64), 64);
        });
    }

    private static BgmSyncPacket decode(RegistryFriendlyByteBuf buf) {
        String stationId = buf.readUtf(64);
        int mode = buf.readVarInt();
        int duckPercent = buf.readVarInt();
        float speakerVolume = buf.readFloat();
        double x = buf.readDouble();
        double y = buf.readDouble();
        double z = buf.readDouble();
        float rangeRadius = buf.readFloat();
        float elapsedSeconds = buf.readFloat();
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES)
            throw new DecoderException("Invalid BGM entry count: " + count);
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String token = buf.readUtf(256);
            int volumePercent = buf.readVarInt();
            entries.add(new Entry(token, volumePercent));
        }
        int sourceCount = buf.readVarInt();
        if (sourceCount < 0 || sourceCount > MAX_AUDIO_SOURCES)
            throw new DecoderException("Invalid BGM audio source count: " + sourceCount);
        Map<String, PlayAnnouncementPacket.AudioSource> sources = new HashMap<>(sourceCount);
        for (int i = 0; i < sourceCount; i++) {
            String token = buf.readUtf(256);
            String url = buf.readUtf(2048);
            String hash = buf.readUtf(64);
            sources.put(token, new PlayAnnouncementPacket.AudioSource(url, hash));
        }
        return new BgmSyncPacket(stationId, mode, duckPercent, speakerVolume, x, y, z, rangeRadius,
            elapsedSeconds, entries, sources);
    }

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BgmSyncPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> BgmController.apply(packet));
    }
}
