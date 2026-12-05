package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostBindSpeakersPacket(BlockPos hostPos, String station, boolean remove,
                                              List<BroadcastHostPlayPacket.SpeakerTarget> targets)
        implements CustomPacketPayload {

    private static final int MAX_TARGETS = 128;

    public static final Type<BroadcastHostBindSpeakersPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_bind_speakers"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostBindSpeakersPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 128);
                buf.writeBoolean(packet.remove());
                buf.writeVarInt(packet.targets().size());
                for (BroadcastHostPlayPacket.SpeakerTarget target : packet.targets()) {
                    buf.writeUtf(target.dimension().toString(), 256);
                    buf.writeBlockPos(target.pos());
                }
            },
            buf -> {
                BlockPos hostPos = buf.readBlockPos();
                String station = buf.readUtf(128);
                boolean remove = buf.readBoolean();
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_TARGETS)
                    throw new DecoderException("Invalid bind target count: " + count);
                List<BroadcastHostPlayPacket.SpeakerTarget> targets = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    String dimension = buf.readUtf(256);
                    ResourceLocation dimensionId;
                    try {
                        dimensionId = ResourceLocation.parse(dimension);
                    } catch (RuntimeException e) {
                        throw new DecoderException("Invalid bind target dimension: " + dimension);
                    }
                    targets.add(new BroadcastHostPlayPacket.SpeakerTarget(dimensionId, buf.readBlockPos()));
                }
                return new BroadcastHostBindSpeakersPacket(hostPos, station, remove, targets);
            });

    public BroadcastHostBindSpeakersPacket {
        targets = List.copyOf(targets);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostBindSpeakersPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> bind(packet, context));
    }

    private static void bind(BroadcastHostBindSpeakersPacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer operator)
                || !BroadcastHostPacketSupport.canUseHost(operator, packet.hostPos()))
            return;

        String station = BroadcastHostPacketSupport.validateStation(packet.station());
        if (station == null || packet.targets().isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.bind_speakers_required"), true);
            return;
        }

        BroadcastHostBlockEntity hostBe = operator.level().getBlockEntity(packet.hostPos())
            instanceof BroadcastHostBlockEntity be ? be : null;
        if (com.trainbroadcast.StationDirectory.isHallRegion(station)) {
            String hostId = com.trainbroadcast.StationDirectory.hallStationId(station);
            if (hostId.isEmpty())
                station = com.trainbroadcast.StationDirectory.hallRegionFor(
                    hostBe == null ? "" : hostBe.getStationId());
        }
        final String binding = station;

        int changed = 0;
        Set<String> seen = new HashSet<>();
        for (BroadcastHostPlayPacket.SpeakerTarget target : packet.targets()) {
            String key = target.dimension() + "|" + target.pos().asLong();
            if (!seen.add(key))
                continue;
            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(operator.server, target.dimension(), target.pos());
            if (speaker == null)
                continue;

            List<String> stations = new ArrayList<>(speaker.getBoundStations());
            boolean had = stations.stream().anyMatch(s -> s.equalsIgnoreCase(binding));
            if (packet.remove()) {
                if (had) {
                    stations.removeIf(s -> s.equalsIgnoreCase(binding));
                    speaker.setBoundStations(stations);
                    changed++;
                }
            } else if (!had) {
                stations.add(binding);
                speaker.setBoundStations(stations);
                changed++;
            }
        }

        if (hostBe != null && !hostBe.getStationId().isBlank()) {
            BroadcastHostProfileManager.HostProfile profile =
                BroadcastHostProfileManager.INSTANCE.getProfile(hostBe.getStationId());
            BroadcastHostProfileManager.INSTANCE.saveSnapshot(
                operator.server, hostBe.getStationId(), hostBe.getChineseName(),
                profile == null ? "" : profile.sourceUrl,
                hostBe.getSelectedStations(), hostBe.getSelectedPresetToken());
        }
        UiToastPacket.show(operator, Component.translatable(
            packet.remove()
                ? "create_stationbroadcast.toast.speakers_unbound"
                : "create_stationbroadcast.toast.speakers_bound",
            changed, com.trainbroadcast.StationDirectory.regionDisplayName(binding)), false);
    }
}
