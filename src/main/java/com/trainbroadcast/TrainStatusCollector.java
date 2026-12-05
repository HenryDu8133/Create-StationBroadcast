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

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

public final class TrainStatusCollector {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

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
        if (server == null || !RailwayBackendApi.isActive()
                || managedStations == null || managedStations.isEmpty())
            return List.of();

        long now = RailwayBackendApi.getCurrentTime();
        List<Row> matched = new ArrayList<>();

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
            int delay = (int) Math.round(train.currentDelay() / 1200.0);
            boolean anomaly = isAnomaly(train);
            String name = train.trainName();
            if (name == null || name.isBlank())
                name = train.trainId().toString();
            String delayReason = train.primaryDelay()
                .map(de.mrjulsen.crn.core.delay.DelayInstance::translationKey)
                .orElse("");

            String category = train.hasCategory() ? text(train.category().name()) : "";
            String crnLine = train.line() == null ? "" : text(train.line().nameOr(""));
            String rawCurrent = train.currentStation() == null ? "" : text(train.currentStation().displayName());
            String rawNext = train.nextStation() == null ? "" : text(train.nextStation().displayName());
            String rawTerminal = text(train.destinationText());
            List<String> stopNames = new ArrayList<>();
            boolean related = false;
            for (StopSnapshot stop : journey.stops()) {
                if (stop.station() == null)
                    continue;
                if (stop.station().displayName() != null)
                    stopNames.add(stop.station().displayName());
                if (!related)
                    related = stationRelated(stop.station().name(), managedStations);
            }
            if (!related)
                continue;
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
            matched.add(row);
        }

        matched.sort((a, b) -> {
            if (a.anomaly() != b.anomaly())
                return a.anomaly() ? -1 : 1;
            if (a.etaSeconds() < 0 && b.etaSeconds() >= 0)
                return 1;
            if (b.etaSeconds() < 0 && a.etaSeconds() >= 0)
                return -1;
            return Integer.compare(a.etaSeconds(), b.etaSeconds());
        });
        return matched;
    }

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
            if (remaining <= 0 || remaining > 1_728_000L)
                return "";
            return LocalTime.now().plusSeconds(remaining / 20L).format(HH_MM);
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String changeNote(TrainSnapshot train) {
        if (train.isCancelled())
            return tr("create_stationbroadcast.status.cancelled");
        if (train.serviceState() == ServiceState.DISRUPTED)
            return tr("create_stationbroadcast.status.disrupted");
        LiveTrainState live = train.liveState();
        if (live == LiveTrainState.SCHEDULE_PAUSED)
            return tr("create_stationbroadcast.status.schedule_paused");
        if (live == LiveTrainState.DERAILED)
            return tr("create_stationbroadcast.status.derailed");
        if (live == LiveTrainState.STALLED)
            return tr("create_stationbroadcast.status.stalled");
        return "";
    }

    private static String tr(String key) {
        return Component.translatable(key).getString();
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String stateText(TrainSnapshot train) {
        LiveTrainState live = train.liveState();
        if (train.isCancelled())
            return tr("create_stationbroadcast.status.cancelled");
        if (live == null)
            return tr("create_stationbroadcast.status.unknown");
        return switch (live) {
            case AT_STATION -> tr("create_stationbroadcast.status.at_station");
            case EN_ROUTE -> tr("create_stationbroadcast.status.en_route");
            case WAITING_FOR_SIGNAL -> tr("create_stationbroadcast.status.waiting_for_signal");
            case DERAILED -> tr("create_stationbroadcast.status.derailed");
            case STALLED -> tr("create_stationbroadcast.status.stalled");
            case SCHEDULE_PAUSED -> tr("create_stationbroadcast.status.schedule_paused");
            case SCHEDULE_COMPLETED -> tr("create_stationbroadcast.status.schedule_completed");
            case NO_SCHEDULE -> tr("create_stationbroadcast.status.no_schedule");
        };
    }

    private static boolean isAnomaly(TrainSnapshot train) {
        LiveTrainState live = train.liveState();
        if (train.isCancelled() || train.serviceState() == ServiceState.DISRUPTED)
            return true;
        if (live == LiveTrainState.DERAILED || live == LiveTrainState.STALLED
                || live == LiveTrainState.WAITING_FOR_SIGNAL)
            return true;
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
        }

        int distanceSeconds = distanceEtaSeconds(position);
        if (timeSeconds < 0)
            return distanceSeconds;
        if (distanceSeconds < 0)
            return timeSeconds;
        return Math.max(timeSeconds, distanceSeconds);
    }

    private static int distanceEtaSeconds(TrainPositionSnapshot position) {
        if (position == null || !position.isMoving())
            return -1;
        double distance = position.distanceToNextStop();
        double speed = Math.abs(position.speed());
        if (distance <= 0.0 || speed <= 0.001)
            return -1;
        double perSecond = speed * 20.0;
        if (perSecond < 0.5)
            return -1;
        return (int) Math.max(0.0, Math.min(86_400.0, distance / perSecond));
    }

    public static String currentPlaying(ServerLevel level, String hostStationId) {
        if (level == null || hostStationId == null || hostStationId.isBlank())
            return "";
        return currentPlaying(level, managedStationsFor(level.getServer(), hostStationId));
    }

    public static String currentPlaying(ServerLevel level, List<String> managedStations) {
        if (level == null || managedStations == null || managedStations.isEmpty())
            return "";
        List<String> playing = new ArrayList<>();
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
