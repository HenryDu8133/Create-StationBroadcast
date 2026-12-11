package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSoundPlayer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.netty.buffer.ByteBuf;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record PlayAnnouncementPacket(long session, List<String> tokens, String title, String station,
                                     float volume, float pitch, int priority,
                                     boolean positional, double x, double y, double z,
                                     float elapsedSeconds, float rangeRadius, Map<String, AudioSource> audioSources,
                                     BlockPos speakerPos)
        implements CustomPacketPayload {

    private static final int MAX_AUDIO_SOURCES = 512;

    public static final Type<PlayAnnouncementPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "play_announcement"));

    private static final StreamCodec<ByteBuf, List<String>> TOKENS =
        ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list());

    public static final StreamCodec<RegistryFriendlyByteBuf, PlayAnnouncementPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarLong(payload.session());
                TOKENS.encode(buf, payload.tokens());
                buf.writeUtf(cut(payload.title(), 64), 64);
                buf.writeUtf(cut(payload.station(), 128), 128);
                buf.writeFloat(payload.volume());
                buf.writeFloat(payload.pitch());
                buf.writeVarInt(payload.priority());
                buf.writeBoolean(payload.positional());
                buf.writeDouble(payload.x());
                buf.writeDouble(payload.y());
                buf.writeDouble(payload.z());
                buf.writeFloat(payload.elapsedSeconds());
                buf.writeFloat(payload.rangeRadius());
                buf.writeVarInt(payload.audioSources().size());
                payload.audioSources().forEach((token, source) -> {
                    buf.writeUtf(cut(token, 256), 256);
                    buf.writeUtf(cut(source == null ? "" : source.url(), 2048), 2048);
                    buf.writeUtf(cut(source == null ? "" : source.hash(), 64), 64);
                });
                buf.writeBlockPos(payload.speakerPos());
            },
            buf -> {
                long session = buf.readVarLong();
                List<String> tokens = TOKENS.decode(buf);
                String title = buf.readUtf(64);
                String station = buf.readUtf(128);
                float volume = buf.readFloat();
                float pitch = buf.readFloat();
                int priority = buf.readVarInt();
                boolean positional = buf.readBoolean();
                double x = buf.readDouble();
                double y = buf.readDouble();
                double z = buf.readDouble();
                float elapsed = buf.readFloat();
                float rangeRadius = buf.readFloat();
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_AUDIO_SOURCES)
                    throw new io.netty.handler.codec.DecoderException(
                        "Invalid remote audio source count: " + count);
                Map<String, AudioSource> sources = new HashMap<>(count);
                for (int i = 0; i < count; i++)
                    sources.put(buf.readUtf(256),
                        new AudioSource(buf.readUtf(2048), buf.readUtf(64)));
                BlockPos speakerPos = buf.readBlockPos();
                return new PlayAnnouncementPacket(
                    session, tokens, title, station, volume, pitch, priority, positional, x, y, z, elapsed,
                    rangeRadius, sources, speakerPos);
            });

    public PlayAnnouncementPacket(long session, List<String> tokens, String title, String station,
                                  float volume, float pitch, int priority,
                                  boolean positional, double x, double y, double z,
                                  float elapsedSeconds, float rangeRadius, BlockPos speakerPos) {
        this(session, tokens, title, station, volume, pitch, priority, positional, x, y, z,
            elapsedSeconds, rangeRadius, Map.of(), speakerPos);
    }

    public PlayAnnouncementPacket {
        tokens = List.copyOf(tokens);
        title = title == null ? "" : title;
        station = station == null ? "" : station;
        audioSources = Map.copyOf(audioSources);
        if (audioSources.size() > MAX_AUDIO_SOURCES)
            throw new IllegalArgumentException("Too many remote audio sources");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(final PlayAnnouncementPacket payload, final IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.play(
            payload.session(), payload.speakerPos(), payload.tokens(), payload.title(), payload.station(),
            payload.audioSources(), payload.volume(), payload.pitch(), payload.priority(),
            payload.positional(), payload.x(), payload.y(), payload.z(), payload.elapsedSeconds(),
            payload.rangeRadius()));
    }

    public record AudioSource(String url, String hash) {}

    /**
     * 按 UTF-8 字节数截断字符串，避免超长标题/站名/token 在编码时抛异常导致服务端崩溃。
     */
    private static String cut(String value, int maxBytes) {
        if (value == null || value.isEmpty())
            return "";
        int bytes = 0;
        int index = 0;
        while (index < value.length()) {
            int codePoint = value.codePointAt(index);
            int length = codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
            if (bytes + length > maxBytes)
                break;
            bytes += length;
            index += Character.charCount(codePoint);
        }
        return index >= value.length() ? value : value.substring(0, index);
    }
}
