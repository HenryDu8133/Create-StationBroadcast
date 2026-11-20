package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.SpeakerBlockEntity;

import io.netty.buffer.ByteBuf;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Client -> server: writes the edited speaker configuration back. This is the
 * only thing the speaker GUI does - binding station names (channels) and
 * setting the coverage box from two corner coordinates.
 */
public record UpdateSpeakerPacket(BlockPos pos, String customName, List<String> stations,
                                  BlockPos corner1, BlockPos corner2, float volume)
        implements CustomPacketPayload {

    public static final Type<UpdateSpeakerPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "update_speaker"));

    private static final StreamCodec<ByteBuf, List<String>> STATIONS =
        ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list());

    /** Edits are only accepted while the player is still near the speaker. */
    private static final double MAX_DISTANCE_SQR = 64.0 * 64.0;
    private static final int MAX_STATIONS = 32;
    private static final int MAX_NAME_LENGTH = 128;

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateSpeakerPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, payload) -> {
                buf.writeBlockPos(payload.pos());
                buf.writeUtf(payload.customName(), 256);
                STATIONS.encode(buf, payload.stations());
                buf.writeBlockPos(payload.corner1());
                buf.writeBlockPos(payload.corner2());
                buf.writeFloat(payload.volume());
            },
            buf -> new UpdateSpeakerPacket(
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

    public static void handle(final UpdateSpeakerPacket payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;

            Level level = player.level();
            if (player.distanceToSqr(Vec3.atCenterOf(payload.pos())) > MAX_DISTANCE_SQR)
                return;
            if (!(level.getBlockEntity(payload.pos()) instanceof SpeakerBlockEntity be))
                return;

            List<String> stations = new ArrayList<>();
            for (String name : payload.stations()) {
                String trimmed = name.trim();
                if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH)
                    continue;
                if (!stations.contains(trimmed))
                    stations.add(trimmed);
                if (stations.size() >= MAX_STATIONS)
                    break;
            }

            List<String> previousStations = List.copyOf(be.getBoundStations());
            be.setCustomName(payload.customName());
            be.setBoundStations(stations);
            be.setCoverage(payload.corner1(), payload.corner2());
            be.setVolume(payload.volume());
            level.sendBlockUpdated(payload.pos(), be.getBlockState(), be.getBlockState(), 3);

            for (String stationId : BroadcastHostProfileManager.INSTANCE.stationIds()) {
                boolean related = stations.stream().anyMatch(station -> station.contains(stationId))
                    || previousStations.stream().anyMatch(station -> station.contains(stationId));
                if (related) {
                    BroadcastHostProfileManager.HostProfile profile =
                        BroadcastHostProfileManager.INSTANCE.getProfile(stationId);
                    BroadcastHostProfileManager.INSTANCE.saveSnapshot(
                        player.getServer(), stationId,
                        profile == null ? "" : profile.chineseName,
                        profile == null ? "" : profile.sourceUrl,
                        profile == null ? List.of() : profile.selectedStations,
                        profile == null ? "" : profile.selectedPresetToken);
                }
            }
        });
    }
}
