package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.trainbroadcast.AnnouncementDetector;
import com.trainbroadcast.ConsoleAnnouncementDispatcher;
import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.AnnouncementContext;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;
import com.trainbroadcast.block.BroadcastConsoleBlock;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import de.mrjulsen.crn.api.core.RailwayBackendApi;
import de.mrjulsen.crn.api.core.snapshot.JourneySnapshot;
import de.mrjulsen.crn.api.core.snapshot.StopSnapshot;
import de.mrjulsen.crn.api.core.snapshot.TrainSnapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleAnnouncePacket(BlockPos consolePos, String trainName, String typeId)
        implements CustomPacketPayload {

    public static final Type<BroadcastConsoleAnnouncePacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_announce"));

    private static final org.slf4j.Logger LOGGER =
        com.mojang.logging.LogUtils.getLogger();

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleAnnouncePacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.consolePos());
                buf.writeUtf(safe(packet.trainName(), 128), 128);
                buf.writeUtf(safe(packet.typeId(), 64), 64);
            },
            buf -> new BroadcastConsoleAnnouncePacket(buf.readBlockPos(), buf.readUtf(128), buf.readUtf(64)));

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleAnnouncePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> run(packet, context));
    }

    private static void run(BroadcastConsoleAnnouncePacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer operator))
            return;
        if (!BroadcastHostPacketSupport.canUseHost(operator, packet.consolePos()))
            return;
        if (!(operator.level().getBlockEntity(packet.consolePos())
                instanceof BroadcastConsoleBlockEntity console))
            return;
        if (BroadcastHostPacketSupport.isThrottled(operator, "console_announce", 250L))
            return;
        String stationId = console.getStationId();
        if (stationId == null || stationId.isBlank())
            return;

        AnnouncementType type = AnnouncementType.byId(packet.typeId());
        if (type != AnnouncementType.APPROACHING && type != AnnouncementType.DOOR_CLOSE)
            return;
        if (!RailwayBackendApi.isActive()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.crn_not_ready"), true);
            return;
        }

        TrainSnapshot train = findTrain(packet.trainName());
        if (train == null) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.train_not_found"), true);
            return;
        }
        Optional<JourneySnapshot> journeyOpt = RailwayBackendApi.getJourney(train.trainId());
        if (journeyOpt.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.train_no_schedule"), true);
            return;
        }
        JourneySnapshot journey = journeyOpt.get();

        List<String> stopNames = new ArrayList<>();
        for (StopSnapshot stop : journey.stops()) {
            if (stop.station() != null && stop.station().displayName() != null)
                stopNames.add(stop.station().displayName());
        }
        String rawCurrent = train.currentStation() == null ? "" : train.currentStation().displayName();
        String rawNext = train.nextStation() == null ? "" : train.nextStation().displayName();
        String terminal = train.destinationText() == null ? "" : train.destinationText();
        String line = StationDirectory.resolveLineCode(stopNames);
        if (line.isEmpty() && train.line() != null)
            line = train.line().nameOr("");
        String platformStation = type == AnnouncementType.APPROACHING ? rawNext : rawCurrent;
        String platform = StationDirectory.platformFor(platformStation);
        if (platform.isEmpty() && train.nextStation() != null && train.nextStation().hasPlatform())
            platform = train.nextStation().platform();

        List<String> managed = BroadcastConsoleBlock.coveredStations(operator.server, stationId);
        String targetStation = matchStation(managed, type == AnnouncementType.APPROACHING ? rawNext : rawCurrent);
        if (targetStation.isEmpty() && managed.size() == 1)
            targetStation = managed.get(0);
        if (targetStation.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.train_station_out_of_range"), true);
            return;
        }

        AnnouncementContext ctx = AnnouncementDetector.withAudioCodes(AnnouncementContext.builder()
            .trainName(displayName(train)).trainId(train.trainId())
            .currentStation(rawCurrent).nextStation(rawNext).terminal(terminal)
            .line(line).platform(platform)
            .build());
        List<String> tokens = TemplateManager.INSTANCE.buildManualTokens(targetStation, type, ctx);
        if (tokens.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.no_manual_template"), true);
            return;
        }

        int priority = type == AnnouncementType.APPROACHING ? 2 : 3;
        int speakers = ConsoleAnnouncementDispatcher.play(operator, List.of(targetStation), tokens,
            type.displayNameString() + " · " + displayName(train), priority,
            type == AnnouncementType.APPROACHING);
        LOGGER.debug("TrainBroadcast console manual announce type={} targetStation={} speakers={} tokens={}",
            type, targetStation, speakers, tokens);
        if (speakers > 0)
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.announce_sent",
                speakers, type.displayName()), false);
    }

    private static TrainSnapshot findTrain(String name) {
        if (name == null || name.isBlank())
            return null;
        for (TrainSnapshot train : RailwayBackendApi.getAllTrains()) {
            if (name.equals(displayName(train)))
                return train;
        }
        for (TrainSnapshot train : RailwayBackendApi.getAllTrains()) {
            if (name.equalsIgnoreCase(displayName(train)))
                return train;
        }
        return null;
    }

    private static String displayName(TrainSnapshot train) {
        String name = train.trainName();
        if (name == null || name.isBlank())
            name = train.trainId().toString();
        return name;
    }

    private static String matchStation(List<String> managed, String raw) {
        if (raw == null || raw.isBlank() || managed.isEmpty())
            return "";
        String rawCode = StationDirectory.stationCode(raw);
        if (!rawCode.isEmpty()) {
            for (String station : managed) {
                if (rawCode.equalsIgnoreCase(StationDirectory.stationCode(station)))
                    return station;
            }
        }
        String lowerRaw = raw.toLowerCase(java.util.Locale.ROOT);
        for (String station : managed) {
            String lower = station.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals(lowerRaw) || lower.contains(lowerRaw) || lowerRaw.contains(lower))
                return station;
        }
        return "";
    }
}
