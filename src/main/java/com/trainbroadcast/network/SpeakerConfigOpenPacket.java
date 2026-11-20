package com.trainbroadcast.network;

import java.util.List;

import com.trainbroadcast.TrainBroadcast;

import io.netty.buffer.ByteBuf;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Server -> client: hands the speaker's current configuration to the player who
 * right-clicked it so the configuration screen can open with the existing
 * values filled in.
 *
 * <p>{@code stations} are the bound station names, which double as the
 * "channels" the speaker listens to. The two corners are the raw (unclamped)
 * coverage box as stored on the block entity.
 */
public record SpeakerConfigOpenPacket(BlockPos pos, String customName, List<String> stations,
                                      BlockPos corner1, BlockPos corner2, float volume)
        implements CustomPacketPayload {

    public static final Type<SpeakerConfigOpenPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "speaker_config_open"));

    private static final StreamCodec<ByteBuf, List<String>> STATIONS =
        ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list());

    public static final StreamCodec<RegistryFriendlyByteBuf, SpeakerConfigOpenPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, payload) -> {
                buf.writeBlockPos(payload.pos());
                buf.writeUtf(payload.customName(), 256);
                STATIONS.encode(buf, payload.stations());
                buf.writeBlockPos(payload.corner1());
                buf.writeBlockPos(payload.corner2());
                buf.writeFloat(payload.volume());
            },
            buf -> new SpeakerConfigOpenPacket(
                buf.readBlockPos(),
                buf.readUtf(256),
                STATIONS.decode(buf),
                buf.readBlockPos(),
                buf.readBlockPos(),
                buf.readFloat()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(final SpeakerConfigOpenPacket payload, final IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.SpeakerConfigScreen.open(payload));
    }
}
