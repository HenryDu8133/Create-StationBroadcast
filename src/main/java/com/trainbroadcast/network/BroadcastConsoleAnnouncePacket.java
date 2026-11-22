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
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 -> 服务端：对控制台选中的车次手动播报「进站预告」或「关门提示」。
 */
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
        String stationId = console.getStationId();
        if (stationId == null || stationId.isBlank())
            return;

        AnnouncementType type = AnnouncementType.byId(packet.typeId());
        if (type != AnnouncementType.APPROACHING && type != AnnouncementType.DOOR_CLOSE)
            return;
        if (!RailwayBackendApi.isActive()) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal("CRN 列车数据尚未就绪"), true);
            return;
        }

        TrainSnapshot train = findTrain(packet.trainName());
        if (train == null) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal("未找到该车次，请刷新列表"), true);
            return;
        }
        Optional<JourneySnapshot> journeyOpt = RailwayBackendApi.getJourney(train.trainId());
        if (journeyOpt.isEmpty()) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal("该车次暂无运行时刻表"), true);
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
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
                "该车次当前/下一站不属于本站范围，无法广播"), true);
            return;
        }

        AnnouncementContext ctx = AnnouncementDetector.withAudioCodes(AnnouncementContext.builder()
            .trainName(displayName(train)).trainId(train.trainId())
            .currentStation(rawCurrent).nextStation(rawNext).terminal(terminal)
            .line(line).platform(platform)
            .build());
        List<String> tokens = TemplateManager.INSTANCE.buildManualTokens(targetStation, type, ctx);
        if (tokens.isEmpty()) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
                "该类型没有可用的播报模板"), true);
            return;
        }

        int speakers = ConsoleAnnouncementDispatcher.play(operator, List.of(targetStation), tokens,
            type.displayName() + " · " + displayName(train));
        LOGGER.info("TrainBroadcast 控制台手动播报 type={} 目标站点={} 音箱={} tokens={}",
            type, targetStation, speakers, tokens);
        if (speakers > 0)
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
                "已向 " + speakers + " 个音箱发送" + type.displayName()), true);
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

    /** 在受管站点里找与 CRN 站名对应的那一个（优先比较站码，其次包含匹配）。 */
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
