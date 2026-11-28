package com.trainbroadcast;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import de.mrjulsen.crn.api.core.RailwayBackendApi;
import de.mrjulsen.crn.api.core.snapshot.JourneySnapshot;
import de.mrjulsen.crn.api.core.snapshot.StopSnapshot;
import de.mrjulsen.crn.api.core.snapshot.TrainPositionSnapshot;
import de.mrjulsen.crn.api.core.snapshot.TrainSnapshot;
import de.mrjulsen.crn.core.timing.StopTimes;
import de.mrjulsen.crn.core.train.LiveTrainState;
import de.mrjulsen.crn.core.train.ServiceState;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 用 CRN 的后端快照汇总列车状态，只返回与广播主机所管理站点相关的列车。
 */
public final class TrainStatusCollector {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /** 一列车的展示数据。 */
    public record Row(String name, String state, String route, int etaSeconds, int delaySeconds,
                      int distance, boolean anomaly, String delayReason,
                      String category, String line, String fromStation, String toStation,
                      String terminal, String platform, String arrivalClock, String departureClock,
                      String changeNote) {}

    public static List<Row> collect(MinecraftServer server, ServerLevel level, String hostStationId) {
        if (server == null || !RailwayBackendApi.isActive()
                || hostStationId == null || hostStationId.isBlank())
            return List.of();
        return collect(server, level, managedStationsFor(server, hostStationId));
    }

    /** 该主机编号对应的受管站点名；由调用方缓存后复用，避免同一个请求里重复扫描全部线路。 */
    public static List<String> managedStationsFor(MinecraftServer server, String hostStationId) {
        if (server == null || hostStationId == null || hostStationId.isBlank())
            return List.of();
        String filter = hostStationId.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String station : CreateStationResolver.collectStationNames(server)) {
            if (station.toLowerCase(Locale.ROOT).contains(filter))
                result.add(station);
        }
        return result;
    }

    public static List<Row> collect(MinecraftServer server, ServerLevel level, List<String> managedStations) {
        if (server == null || !RailwayBackendApi.isActive())
            return List.of();
        boolean managed = managedStations != null && !managedStations.isEmpty();

        long now = RailwayBackendApi.getCurrentTime();
        List<Row> matched = new ArrayList<>();
        List<Row> all = new ArrayList<>();

        for (TrainSnapshot train : RailwayBackendApi.getAllTrains()) {
            Optional<JourneySnapshot> journeyOpt = RailwayBackendApi.getJourney(train.trainId());
            if (journeyOpt.isEmpty())
                continue;
            JourneySnapshot journey = journeyOpt.get();

            Optional<TrainPositionSnapshot> positionOpt = RailwayBackendApi.getPosition(train.trainId());
            int distance = 0;
            TrainPositionSnapshot position = null;
            if (positionOpt.isPresent()) {
                position = positionOpt.get();
                if (!position.dimension().equals(level.dimension().location()))
                    continue;
                distance = (int) Math.round(position.distanceToNextStop());
            }

            String state = stateText(train);
            String route = routeText(train);
            int eta = etaSeconds(journey, train, now, position);
            // CRN 的时间单位是 tick：1200 tick = 1 分钟
            int delay = (int) Math.round(train.currentDelay() / 1200.0);
            boolean anomaly = isAnomaly(train);
            String name = train.trainName();
            if (name == null || name.isBlank())
                name = train.trainId().toString();
            // 晚点原因：取 CRN 的主延误原因翻译键，客户端本地化显示
            String delayReason = train.primaryDelay()
                .map(de.mrjulsen.crn.core.delay.DelayInstance::translationKey)
                .orElse("");

            String category = train.hasCategory() ? text(train.category().name()) : "";
            String crnLine = train.line() == null ? "" : text(train.line().nameOr(""));
            String rawCurrent = train.currentStation() == null ? "" : text(train.currentStation().displayName());
            String rawNext = train.nextStation() == null ? "" : text(train.nextStation().displayName());
            String rawTerminal = text(train.destinationText());
            // 站点列表与“是否属于本主机”在同一次遍历里算完，避免重复遍历车站列表
            List<String> stopNames = new ArrayList<>();
            boolean related = false;
            for (StopSnapshot stop : journey.stops()) {
                if (stop.station() == null)
                    continue;
                if (stop.station().displayName() != null)
                    stopNames.add(stop.station().displayName());
                if (managed && !related)
                    related = stationRelated(stop.station().name(), managedStations);
            }
            String detectedLine = StationDirectory.resolveLineName(stopNames);
            String line = detectedLine.isEmpty() ? crnLine : detectedLine;
            String fromStation = StationDirectory.chineseName(rawCurrent);
            String toStation = StationDirectory.chineseName(rawNext);
            String terminal = StationDirectory.chineseName(rawTerminal);
            de.mrjulsen.crn.api.core.ref.StationRef platformRef = train.nextStation();
            String platformSource = !rawNext.isBlank() ? rawNext : rawCurrent;
            String platform = StationDirectory.platformFor(platformSource);
            if (platform.isEmpty() && platformRef != null && platformRef.hasPlatform())
                platform = text(platformRef.platform());
            String arrivalClock = clock(journey, now, true);
            String departureClock = clock(journey, now, false);
            String changeNote = changeNote(train);

            Row row = new Row(name, state, route, eta, delay, distance, anomaly, delayReason,
                category, line, fromStation, toStation, terminal, platform,
                arrivalClock, departureClock, changeNote);
            if (!managed) {
                all.add(row);
            } else if (related) {
                matched.add(row);
            } else if (matched.isEmpty()) {
                // 只保留“出现第一辆匹配列车之前”的行，供完全无匹配时回退显示
                all.add(row);
            }
        }

        // 主机编号没有匹配到任何站点/列车时回退显示全部列车，避免整页空白
        List<Row> rows = managed && !matched.isEmpty() ? matched : all;

        rows.sort((a, b) -> {
            if (a.anomaly() != b.anomaly())
                return a.anomaly() ? -1 : 1;
            if (a.etaSeconds() < 0 && b.etaSeconds() >= 0)
                return 1;
            if (b.etaSeconds() < 0 && a.etaSeconds() >= 0)
                return -1;
            return Integer.compare(a.etaSeconds(), b.etaSeconds());
        });
        return rows;
    }

    /** 站点名是否属于受管站点集合（互为包含即视为相关）。 */
    private static boolean stationRelated(String name, List<String> managedStations) {
        if (name == null || name.isBlank())
            return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String managedName : managedStations) {
            String key = managedName.toLowerCase(Locale.ROOT);
            if (key.equals(lower) || lower.contains(key) || key.contains(lower))
                return true;
        }
        return false;
    }

    /** 预计到站 / 发车时刻（服务器本地时间 HH:mm）；没有数据时返回空串。 */
    private static String clock(JourneySnapshot journey, long now, boolean arrival) {
        try {
            Optional<StopSnapshot> stopOpt = arrival ? journey.nextStop() : journey.currentStop();
            if (stopOpt.isEmpty())
                return "";
            StopSnapshot stop = stopOpt.get();
            StopTimes realtime = stop.realtime();
            long remaining = realtime != null && realtime.isKnown()
                ? (arrival ? realtime.arrivalIn(now) : realtime.departureIn(now))
                : (arrival ? stop.scheduled().arrivalIn(now) : stop.scheduled().departureIn(now));
            // CRN 时间单位是 tick；上限按 24 小时换算
            if (remaining <= 0 || remaining > 1_728_000L)
                return "";
            return LocalTime.now().plusSeconds(remaining / 20L).format(HH_MM);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** 变更情况：取消 / 中断 / 暂停等异常状态。 */
    private static String changeNote(TrainSnapshot train) {
        if (train.isCancelled())
            return "已取消";
        if (train.serviceState() == ServiceState.DISRUPTED)
            return "运营中断";
        LiveTrainState live = train.liveState();
        if (live == LiveTrainState.SCHEDULE_PAUSED)
            return "时刻表暂停";
        if (live == LiveTrainState.DERAILED)
            return "脱轨";
        if (live == LiveTrainState.STALLED)
            return "停滞";
        return "";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stateText(TrainSnapshot train) {
        LiveTrainState live = train.liveState();
        if (train.isCancelled())
            return "已取消";
        if (live == null)
            return "未知";
        return switch (live) {
            case AT_STATION -> "停站中";
            case EN_ROUTE -> "运行中";
            case WAITING_FOR_SIGNAL -> "等信号";
            case DERAILED -> "脱轨";
            case STALLED -> "停滞";
            case SCHEDULE_PAUSED -> "时刻表暂停";
            case SCHEDULE_COMPLETED -> "已跑完";
            case NO_SCHEDULE -> "无时刻表";
        };
    }

    private static boolean isAnomaly(TrainSnapshot train) {
        LiveTrainState live = train.liveState();
        if (train.isCancelled() || train.serviceState() == ServiceState.DISRUPTED)
            return true;
        if (live == LiveTrainState.DERAILED || live == LiveTrainState.STALLED
                || live == LiveTrainState.WAITING_FOR_SIGNAL)
            return true;
        // 晚点超过 1 分钟（1200 tick）算异常
        return train.currentDelay() > 1200;
    }

    private static String routeText(TrainSnapshot train) {
        String current = train.currentStation() == null ? "" : train.currentStation().displayName();
        String next = train.nextStation() == null ? "" : train.nextStation().displayName();
        if (current == null || current.isBlank())
            current = "";
        if (next == null || next.isBlank())
            next = "";
        if (current.isEmpty() && next.isEmpty())
            return "";
        if (next.isEmpty())
            return current;
        if (current.isEmpty())
            return "→ " + next;
        return current + " → " + next;
    }

    /**
     * 预计到站秒数。
     *
     * <p>优先直接使用 CRN 的实时到站倒计时（{@code realtime().arrivalIn}，
     * 没有实时数据时退回计划时间）；再用「剩余距离 ÷ 当前速度」做一次下限校验，
     * 取两者较大值，避免 CRN 数据滞后时出现「还有 62 格却 3 秒到站」。
     */
    private static int etaSeconds(JourneySnapshot journey, TrainSnapshot train, long now,
                                  TrainPositionSnapshot position) {
        int timeSeconds = -1;
        try {
            Optional<StopSnapshot> nextStop = journey.nextStop();
            if (nextStop.isPresent()) {
                StopSnapshot stop = nextStop.get();
                StopTimes realtime = stop.realtime();
                long remaining = realtime != null && realtime.isKnown()
                    ? realtime.arrivalIn(now)
                    : stop.scheduled().arrivalIn(now);
                if (remaining > 0)
                    timeSeconds = (int) Math.min(86_400L, remaining / 20L);
            }
            if (timeSeconds < 0) {
                Optional<StopSnapshot> currentStop = journey.currentStop();
                if (currentStop.isPresent()) {
                    StopTimes realtime = currentStop.get().realtime();
                    long remaining = realtime != null && realtime.isKnown()
                        ? realtime.departureIn(now)
                        : currentStop.get().scheduled().departureIn(now);
                    if (remaining > 0)
                        timeSeconds = (int) Math.min(86_400L, remaining / 20L);
                }
            }
        } catch (RuntimeException ignored) {
            // CRN 数据不全时忽略
        }

        int distanceSeconds = distanceEtaSeconds(position);
        if (timeSeconds < 0)
            return distanceSeconds;
        if (distanceSeconds < 0)
            return timeSeconds;
        return Math.max(timeSeconds, distanceSeconds);
    }

    /** 用「剩余距离 ÷ 当前速度」估算到站秒数；列车静止或数据缺失时返回 -1。 */
    private static int distanceEtaSeconds(TrainPositionSnapshot position) {
        if (position == null || !position.isMoving())
            return -1;
        double distance = position.distanceToNextStop();
        double speed = Math.abs(position.speed());
        if (distance <= 0.0 || speed <= 0.001)
            return -1;
        // CRN 的速度单位是 格/tick，换算成 格/秒
        double perSecond = speed * 20.0;
        if (perSecond < 0.5)
            return -1;
        return (int) Math.max(0.0, Math.min(86_400.0, distance / perSecond));
    }

    /** 当前正在通过受管站点音箱播放的音频（用于状态页显示）。 */
    public static String currentPlaying(ServerLevel level, String hostStationId) {
        if (level == null || hostStationId == null || hostStationId.isBlank())
            return "";
        return currentPlaying(level, managedStationsFor(level.getServer(), hostStationId));
    }

    public static String currentPlaying(ServerLevel level, List<String> managedStations) {
        if (level == null || managedStations == null || managedStations.isEmpty())
            return "";
        List<String> playing = new ArrayList<>();
        // 只遍历正在播放的音箱
        for (com.trainbroadcast.block.SpeakerBlockEntity speaker : SpeakerRegistry.getPlaying(level)) {
            boolean related = false;
            for (String bound : speaker.getBoundStations()) {
                for (String managed : managedStations) {
                    if (managed.equalsIgnoreCase(bound)) {
                        related = true;
                        break;
                    }
                }
                if (related)
                    break;
            }
            if (related)
                playing.add(String.join(" + ", speaker.getActiveTokens()));
        }
        return String.join(" / ", playing);
    }

    private TrainStatusCollector() {
    }
}
