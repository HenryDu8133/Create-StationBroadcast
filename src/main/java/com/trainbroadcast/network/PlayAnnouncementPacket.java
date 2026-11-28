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

/**
 * Sent server -> client when an announcement should be played. Carries the
 * ordered list of audio tokens (e.g. {@code ["ksts", "ja-fc1", "ch-fc4"]})
 * which the client resolves to local WAV/OGG clips and stitches back together
 * through the vanilla sound engine.
 *
 * <p>{@code session} + {@code elapsedSeconds} form the server timeline: a client
 * that only learns about the broadcast halfway through (walked into a speaker's
 * coverage box, just joined, packet jitter) drops into the matching position
 * instead of restarting from the top. {@code positional} selects between a
 * speaker-anchored 3D sound and a non-positional one for the "no speakers
 * bound" global fallback.
 */
public record PlayAnnouncementPacket(long session, List<String> tokens, String title, String station,
                                     float volume, float pitch, int priority,
                                     boolean positional, double x, double y, double z,
                                     float elapsedSeconds, Map<String, AudioSource> audioSources,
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
                buf.writeUtf(payload.title(), 64);
                buf.writeUtf(payload.station() == null ? "" : payload.station(), 128);
                buf.writeFloat(payload.volume());
                buf.writeFloat(payload.pitch());
                buf.writeVarInt(payload.priority());
                buf.writeBoolean(payload.positional());
                buf.writeDouble(payload.x());
                buf.writeDouble(payload.y());
                buf.writeDouble(payload.z());
                buf.writeFloat(payload.elapsedSeconds());
                buf.writeVarInt(payload.audioSources().size());
                payload.audioSources().forEach((token, source) -> {
                    buf.writeUtf(token, 256);
                    buf.writeUtf(source.url(), 2048);
                    buf.writeUtf(source.hash(), 64);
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
                    session, tokens, title, station, volume, pitch, priority, positional, x, y, z, elapsed, sources,
                    speakerPos);
            });

    public PlayAnnouncementPacket(long session, List<String> tokens, String title, String station,
                                  float volume, float pitch, int priority,
                                  boolean positional, double x, double y, double z,
                                  float elapsedSeconds, BlockPos speakerPos) {
        this(session, tokens, title, station, volume, pitch, priority, positional, x, y, z,
            elapsedSeconds, Map.of(), speakerPos);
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
            payload.positional(), payload.x(), payload.y(), payload.z(), payload.elapsedSeconds()));
    }

    public record AudioSource(String url, String hash) {}
}
