package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.AnnouncementSoundPlayer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.netty.buffer.ByteBuf;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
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
public record PlayAnnouncementPacket(long session, List<String> tokens, float volume, float pitch,
                                     boolean positional, double x, double y, double z,
                                     float elapsedSeconds, Map<String, AudioSource> audioSources,
                                     BlockPos minCorner, BlockPos maxCorner)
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
                buf.writeFloat(payload.volume());
                buf.writeFloat(payload.pitch());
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
                buf.writeBoolean(payload.minCorner() != null && payload.maxCorner() != null);
                if (payload.minCorner() != null && payload.maxCorner() != null) {
                    buf.writeBlockPos(payload.minCorner());
                    buf.writeBlockPos(payload.maxCorner());
                }
            },
            buf -> {
                long session = buf.readVarLong();
                List<String> tokens = TOKENS.decode(buf);
                float volume = buf.readFloat();
                float pitch = buf.readFloat();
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
                BlockPos minCorner = null;
                BlockPos maxCorner = null;
                if (buf.readBoolean()) {
                    minCorner = buf.readBlockPos();
                    maxCorner = buf.readBlockPos();
                }
                return new PlayAnnouncementPacket(
                    session, tokens, volume, pitch, positional, x, y, z, elapsed, sources,
                    minCorner, maxCorner);
            });

    public PlayAnnouncementPacket(long session, List<String> tokens, float volume, float pitch,
                                  boolean positional, double x, double y, double z,
                                  float elapsedSeconds) {
        this(session, tokens, volume, pitch, positional, x, y, z, elapsedSeconds, Map.of(), null, null);
    }

    public PlayAnnouncementPacket(long session, List<String> tokens, float volume, float pitch,
                                  boolean positional, double x, double y, double z,
                                  float elapsedSeconds, Map<String, AudioSource> audioSources) {
        this(session, tokens, volume, pitch, positional, x, y, z, elapsedSeconds, audioSources, null, null);
    }

    public PlayAnnouncementPacket {
        tokens = List.copyOf(tokens);
        audioSources = Map.copyOf(audioSources);
        if (audioSources.size() > MAX_AUDIO_SOURCES)
            throw new IllegalArgumentException("Too many remote audio sources");
    }

    /** True when {@code pos} lies inside the speaker coverage box carried by this packet. */
    public boolean insideCoverage(BlockPos pos) {
        if (minCorner == null || maxCorner == null)
            return true;
        return pos.getX() >= minCorner.getX() && pos.getX() <= maxCorner.getX()
            && pos.getY() >= minCorner.getY() && pos.getY() <= maxCorner.getY()
            && pos.getZ() >= minCorner.getZ() && pos.getZ() <= maxCorner.getZ();
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(final PlayAnnouncementPacket payload, final IPayloadContext context) {
        context.enqueueWork(() -> AnnouncementSoundPlayer.play(
            payload.session(), payload.tokens(), payload.audioSources(), payload.volume(), payload.pitch(),
            payload.positional(), payload.x(), payload.y(), payload.z(), payload.elapsedSeconds(),
            payload.minCorner(), payload.maxCorner()));
    }

    public record AudioSource(String url, String hash) {}
}
