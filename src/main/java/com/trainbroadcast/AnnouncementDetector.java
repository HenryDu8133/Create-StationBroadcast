package com.trainbroadcast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.schedule.Schedule;
import com.simibubi.create.content.trains.schedule.ScheduleEntry;
import com.simibubi.create.content.trains.schedule.destination.DestinationInstruction;
import com.simibubi.create.content.trains.station.GlobalStation;
import de.mrjulsen.crn.api.event.RailwayBackendEvents;
import de.mrjulsen.crn.api.event.RailwayBackendListener;
import de.mrjulsen.crn.api.core.RailwayBackendApi;
import de.mrjulsen.crn.api.core.ref.StationRef;
import de.mrjulsen.crn.api.core.snapshot.JourneySnapshot;
import de.mrjulsen.crn.api.core.snapshot.TrainPositionSnapshot;
import de.mrjulsen.crn.api.core.snapshot.TrainSnapshot;
import de.mrjulsen.crn.api.core.snapshot.StopSnapshot;
import de.mrjulsen.crn.api.core.StopVisitState;
import de.mrjulsen.crn.core.timing.StopTimes;

import com.trainbroadcast.announcement.AnnouncementContext;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;
import com.trainbroadcast.announcement.StationUplinkManager;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public class AnnouncementDetector implements RailwayBackendListener {

    private static final org.slf4j.Logger LOGGER =
        com.mojang.logging.LogUtils.getLogger();

    private static final long ASSUMED_CLIP_TICKS = 15L * 20L;
    private static final long BROADCAST_RENEW_WINDOW_MS = 60_000L;
    private static final long BROADCAST_HARD_LIMIT_MS = 10 * 60 * 1000L;
    private static final long BROADCAST_RENEW_LEAD_MS = 15_000L;
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1L);
    private static final long DOOR_CLOSE_LEAD_TICKS = 260L;
    private static final int DOOR_CLOSE_SETTLE_TICKS = 60;
    private static final float DOOR_CLOSE_STOP_SPEED_BPS = 0.1F;
    private static final float DOOR_CLOSE_DEPART_SPEED_BPS = 0.5F;
    private static final long DOOR_CLOSE_MIN_STAY_TICKS = 200L;
    private static final int DETECT_INTERVAL_TICKS = 2;
    private static final int STATE_PRUNE_INTERVAL = 300;

    private final Map<UUID, TrainState> states = new HashMap<>();
    private final Map<Long, ActiveBroadcast> broadcasts = new HashMap<>();
    private int tickCounter;
    private int pruneCounter = STATE_PRUNE_INTERVAL;

    @Override
    public void onDelaysChanged(TrainSnapshot train) {
        if (train == null) return;
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        if (server.isSameThread())
            handleDelay(server, train);
        else
            server.execute(() -> handleDelay(server, train));
    }

    private void handleDelay(MinecraftServer server, TrainSnapshot train) {
        TrainState state = states.computeIfAbsent(train.trainId(), id -> new TrainState());

        int minutes = (int) (train.currentDelay() / 1200);
        boolean hasCause = train.primaryDelay().isPresent() || train.isDelayed();
        if (minutes < 1 && !hasCause) {
            state.lastDelayMinutes = 0;
            return;
        }
        minutes = Math.max(1, minutes);
        if (minutes <= state.lastDelayMinutes) return;

        if (state.delayCooldown > 0) return;
        state.lastDelayMinutes = minutes;
        state.delayCooldown = TrainBroadcastConfig.DELAY_COOLDOWN_TICKS.get();

        String terminal = train.destinationText() == null ? "" : train.destinationText();
        String current = stationName(train.currentStation());
        String next = stationName(train.nextStation());
        String trainName = train.trainName();

        String codeSource = !next.isBlank() ? next : !current.isBlank() ? current : terminal;
        String lineName = "";
        int dash = codeSource.indexOf('-');
        if (dash > 0)
            lineName = codeSource.substring(0, dash);
        if (lineName.isBlank() && train.hasLine())
            lineName = train.line().nameOr("");
        String platform = platformFor(!next.isBlank() ? next : !current.isBlank() ? current : terminal);

        AnnouncementContext ctx = AnnouncementContext.builder()
            .trainName(trainName).trainId(train.trainId())
            .currentStation(current)
            .nextStation(next).terminal(terminal)
            .line(lineName).platform(platform)
            .delayMinutes(minutes)
            .delayReason(RemoteAudioIndexManager.resolveDelayReason(delayReasonFor(train)))
            .build();

        String announceAt = !next.isBlank() ? next : terminal;
        if (!announceAt.isBlank()) {
            announce(server, announceAt, AnnouncementType.DELAY_SIGNAL, ctx);
            StationUplinkManager.reportEvent(announceAt, "delayed", trainName);
        }
    }

    /** CRN 延误原因 ID → 音频库原因 token；无对应音频时由 resolveDelayReason 回退 default_delay。 */
    private static String delayReasonFor(TrainSnapshot train) {
        String id = train.primaryDelay()
            .map(delay -> delay.causeId() == null ? "" : delay.causeId().getPath())
            .orElse("");
        return switch (id) {
            case "previous_journey" -> "prev";
            case "train_ahead" -> "delaytrain";
            case "priority_other_train" -> "prio";
            case "signal_malfunction" -> "signal";
            case "broken_track" -> "track";
            case "staff_shortage" -> "staff";
            case "no_route", "platform_occupied" -> "ops";
            case "cancelled", "schedule_paused" -> "oos";
            case "stalled" -> "stalled";
            case "extended_stop" -> "extended_stop";
            case "derailed" -> "derailed";
            default -> "default_delay";
        };
    }

    @Override
    public void onServiceStateChanged(TrainSnapshot train,
                                      de.mrjulsen.crn.core.train.ServiceState previous,
                                      de.mrjulsen.crn.core.train.ServiceState current) {
        if (train == null || current != de.mrjulsen.crn.core.train.ServiceState.DISRUPTED)
            return;
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        if (server.isSameThread())
            handleCancelled(server, train);
        else
            server.execute(() -> handleCancelled(server, train));
    }

    private void handleCancelled(MinecraftServer server, TrainSnapshot train) {
        TrainState state = states.computeIfAbsent(train.trainId(), id -> new TrainState());
        if (state.wasCancelled) return;
        state.wasCancelled = true;
        announceCancelled(server, train);
    }

    private void announceCancelled(MinecraftServer server, TrainSnapshot train) {
        String terminal = train.destinationText() == null ? "" : train.destinationText();
        String next = stationName(train.nextStation());
        String current = stationName(train.currentStation());
        String codeSource = !next.isBlank() ? next : !current.isBlank() ? current : terminal;

        String lineName = "";
        int dash = codeSource.indexOf('-');
        if (dash > 0)
            lineName = codeSource.substring(0, dash);
        if (lineName.isBlank() && train.hasLine())
            lineName = train.line().nameOr("");

        AnnouncementContext ctx = AnnouncementContext.builder()
            .trainName(train.trainName()).trainId(train.trainId())
            .currentStation(current).nextStation(next).terminal(terminal)
            .line(lineName).platform(platformFor(codeSource))
            .build();

        // 停运影响整趟车，沿途相关站点都尝试广播，避免只播到用户不在的站。
        java.util.LinkedHashSet<String> stations = new java.util.LinkedHashSet<>();
        if (!next.isBlank()) stations.add(next);
        if (!current.isBlank()) stations.add(current);
        if (!terminal.isBlank()) stations.add(terminal);
        for (String station : stations)
            announce(server, station, AnnouncementType.CANCELLED, ctx);
    }

    private static String stationName(StationRef ref) {
        if (ref == null || !ref.isKnown())
            return "";
        String name = ref.name();
        return name == null ? "" : name;
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        try {
            MinecraftServer server = event.getServer();
            if (server == null)
                return;
            if (++this.tickCounter < DETECT_INTERVAL_TICKS)
                return;
            this.tickCounter = 0;

            tickBroadcasts(server);
            if (server.getPlayerList().getPlayerCount() == 0)
                return;

            if (--this.pruneCounter <= 0) {
                this.pruneCounter = STATE_PRUNE_INTERVAL;
                states.keySet().removeIf(id -> !Create.RAILWAYS.trains.containsKey(id));
            }

            for (Train train : Create.RAILWAYS.trains.values()) {
                if (train == null) continue;
                TrainState state = states.computeIfAbsent(train.id, id -> new TrainState());
                tickTrain(server, train, state);
            }
        } catch (Throwable t) {
            LOGGER.error("TrainBroadcast train status detection failed, skipping this tick", t);
        }
    }

    public void clear() {
        states.clear();
        broadcasts.clear();
        DeferredAnnouncements.clear();
        tickCounter = 0;
        pruneCounter = STATE_PRUNE_INTERVAL;
    }

    private void tickTrain(MinecraftServer server, Train train, TrainState state) {
        if (state.delayCooldown > 0)
            state.delayCooldown = Math.max(0, state.delayCooldown - DETECT_INTERVAL_TICKS);
        if (train.graph == null) return;
        boolean haveSchedule = train.runtime != null && train.runtime.schedule != null;

        long now = server.getTickCount();
        TrainSnapshot crn = crnSnapshot(train);

        GlobalStation destination = train.navigation != null ? train.navigation.destination : null;
        GlobalStation current = train.getCurrentStation();
        String currentName = current != null ? current.name : state.arrivedStation;
        String terminal = getTerminal(train);
        String next = getNext(train, destination, currentName);
        String trainName = train.name == null ? train.id.toString() : train.name.getString();
        if (crn != null && crn.destination() != null && crn.destination().isKnown()) {
            String destName = crn.destination().name();
            if (destName != null && !destName.isBlank())
                terminal = destName;
        }
        String lineName = "";
        String code = currentName != null ? currentName : terminal;
        int dash = code == null ? -1 : code.indexOf('-');
        if (dash > 0)
            lineName = code.substring(0, dash);
        if (lineName.isBlank() && crn != null && crn.hasLine())
            lineName = crn.line().nameOr("");
        if (crn != null) {
            StationRef crnNext = crn.nextStation();
            if (crnNext != null && crnNext.isKnown()) {
                String nextName = crnNext.name();
                if (nextName != null && !nextName.isBlank()
                        && (currentName == null || !nextName.equals(currentName)))
                    next = nextName;
            }
        }
        String platformStation = current != null ? current.name
            : destination != null ? destination.name : terminal;
        String platform = platformFor(platformStation);

        String announceNext = next == null ? "" : next;
        if (announceNext.equals(currentName) || announceNext.equals(terminal))
            announceNext = "";

        // --- Train cancelled (polling fallback) -------------------------------
        if (crn != null) {
            boolean cancelled = crn.isCancelled();
            if (!cancelled)
                state.wasCancelled = false;
            else if (!state.wasCancelled) {
                state.wasCancelled = true;
                announceCancelled(server, crn);
            }
        }

        // --- Derailment -------------------------------------------------------
        if (train.derailed != state.wasDerailed) {
            state.wasDerailed = train.derailed;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(current != null ? current.name : terminal)
                .line(lineName).platform(platform)
                .customText(train.derailed ? "derailed" : "recovered")
                .build();
            announce(server, pickStation(current, destination, terminal),
                AnnouncementType.DERAILMENT, ctx);
        }
        if (train.derailed) return;

        // --- Delay polling (CRN 事件可能漏发，这里兜底) -------------------------
        if (crn != null) {
            int delayMinutes = (int) (crn.currentDelay() / 1200);
            boolean hasCause = crn.primaryDelay().isPresent() || crn.isDelayed();
            if (delayMinutes < 1 && !hasCause)
                state.lastDelayMinutes = 0;
            else
                handleDelay(server, crn);
        }

        // --- End of tracks (no navigation destination while graph is idle) ----
        if (haveSchedule && destination == null && current == null
                && train.navigation != null && train.navigation.destination == null
                && !state.endOfTracksFired) {
            state.endOfTracksFired = true;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .terminal(terminal).nextStation(next)
                .line(lineName).platform(platform)
                .build();
            announce(server, terminal, AnnouncementType.END_OF_TRACKS, ctx);
        }
        if (destination != null || current != null) state.endOfTracksFired = false;

        // --- Transit status (path lost / recovered) ---------------------------
        if (train.navigation != null) {
            boolean noPath = train.navigation.destination == null
                && destination == null && current == null && haveSchedule;
            if (noPath != state.pathLost) {
                state.pathLost = noPath;
                AnnouncementContext ctx = AnnouncementContext.builder()
                    .trainName(trainName).trainId(train.id)
                    .currentStation(current != null ? current.name : terminal)
                    .nextStation(next).terminal(terminal)
                    .line(lineName).platform(platform)
                    .customText(noPath ? "lost" : "recovered")
                    .build();
                announce(server, pickStation(current, destination, terminal),
                    AnnouncementType.TRANSIT_STATUS, ctx);
            }
        }

        if (!haveSchedule || train.runtime.paused) return;

        JourneySnapshot journey = crnJourney(train);
        TrainPositionSnapshot position = crnPosition(train);
        float speed = trainSpeedBps(train, position);

        // --- Door close chime ------------------------------------------------
        if (current != null) {
            long dwellTicks = state.arrivedAtTick > 0 ? now - state.arrivedAtTick : -1L;
            boolean stopped = speed < DOOR_CLOSE_STOP_SPEED_BPS;

            DoorStopInfo info = doorStopInfo(journey, current.name);
            if (info != null && info.stayTicks() >= DOOR_CLOSE_MIN_STAY_TICKS) {
                long impliedDeparture = now + info.departureInTicks();
                boolean fullDwellAhead = info.departureInTicks() >= Math.round(info.stayTicks() * 0.8);
                if (state.doorDepartureAtTick <= 0 && info.departureInTicks() > 0 && fullDwellAhead) {
                    state.doorDepartureAtTick = impliedDeparture;
                } else if (state.doorDepartureAtTick > 0 && fullDwellAhead
                        && impliedDeparture > state.doorDepartureAtTick + DOOR_CLOSE_LEAD_TICKS) {
                    state.doorDepartureAtTick = impliedDeparture;
                }
            }

            if (stopped) {
                if (state.stoppedSinceTick <= 0)
                    state.stoppedSinceTick = (int) now;
                long stoppedTicks = now - state.stoppedSinceTick;
                if (stoppedTicks >= DOOR_CLOSE_SETTLE_TICKS)
                    state.doorStopReached = true;
                if (!state.doorCloseFired
                        && state.doorDepartureAtTick > 0
                        && stoppedTicks >= DOOR_CLOSE_SETTLE_TICKS
                        && now >= state.doorDepartureAtTick - DOOR_CLOSE_LEAD_TICKS
                        && now <= state.doorDepartureAtTick + DOOR_CLOSE_LEAD_TICKS) {
                    fireDoorClose(server, state, current.name, trainName, train.id, next, terminal,
                        lineName, platform, "schedule countdown", speed, dwellTicks, info);
                }
            } else {
                long stoppedTicks = state.stoppedSinceTick > 0 ? now - state.stoppedSinceTick : 0L;
                if (!state.doorCloseFired
                        && state.doorDepartureAtTick <= 0
                        && stoppedTicks >= DOOR_CLOSE_SETTLE_TICKS
                        && speed >= DOOR_CLOSE_DEPART_SPEED_BPS) {
                    fireDoorClose(server, state, current.name, trainName, train.id, next, terminal,
                        lineName, platform, "train departing", speed, dwellTicks, info);
                }
                state.stoppedSinceTick = 0;
            }
        } else {
            state.arrivedAtTick = 0;
            state.stoppedSinceTick = 0;
        }

        // --- Schedule condition dwell ----------------------------------------

        // --- Schedule complete (non-cyclic schedule finished last entry) ------
        Schedule schedule = train.runtime.schedule;
        int curEntryIdx = train.runtime.currentEntry;
        if (!schedule.cyclic
                && curEntryIdx >= schedule.entries.size() - 1
                && train.navigation != null
                && train.navigation.destination == null
                && current != null
                && !state.scheduleCompleteFired) {
            state.scheduleCompleteFired = true;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(current.name).terminal(terminal)
                .line(lineName).platform(platform)
                .build();
            announce(server, current.name, AnnouncementType.SCHEDULE_COMPLETE, ctx);
        }
        if (curEntryIdx < schedule.entries.size() - 1 || schedule.cyclic)
            state.scheduleCompleteFired = false;

        // --- Approaching ------------------------------------------------------
        boolean approaching;
        int etaSeconds = arrivalEtaSeconds(journey, train, position);
        if (etaSeconds > 0) {
            approaching = etaSeconds <= TrainBroadcastConfig.APPROACH_ETA_SECONDS.get();
        } else {
            double approachDistance = TrainBroadcastConfig.APPROACH_DISTANCE.get();
            approaching = train.navigation != null
                && train.navigation.distanceToDestination > 0
                && train.navigation.distanceToDestination <= approachDistance;
        }
        if (destination != null
                && approaching
                && (state.approachedStation == null || !state.approachedStation.equals(destination.id))) {
            state.approachedStation = destination.id;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(current != null ? current.name : "")
                .nextStation(destination.name).terminal(terminal)
                .line(lineName).platform(platform)
                .build();
            announce(server, destination.name, AnnouncementType.APPROACHING, ctx);
            StationUplinkManager.reportEvent(destination.name, "approaching", trainName);
        }

        // --- Arrival ----------------------------------------------------------
        if (current != null && state.arrivedStation == null) {
            state.arrivedStation = current.name;
            state.arrivedAtTick = (int) now;
            state.stoppedSinceTick = 0;
            state.doorCloseFired = false;
            state.doorStopReached = false;
            state.doorDepartureAtTick = 0;
            DoorStopInfo info = doorStopInfo(journey, current.name);
            LOGGER.debug("TrainBroadcast arrival @ {} train={} crn-stop={} schedule-depart-in={}tick planned-stay={}tick realtime={}",
                current.name, trainName,
                info == null ? "none" : info.station(),
                info == null ? -1L : info.departureInTicks(),
                info == null ? -1L : info.stayTicks(),
                info == null ? "-" : info.realtime());
            StationUplinkManager.reportEvent(current.name, "arrived", trainName);
        }

        // --- Departure --------------------------------------------------------
        if (current == null && state.arrivedStation != null) {
            String from = state.arrivedStation;
            DoorStopInfo leaveInfo = doorStopInfo(journey, from);
            boolean stillWaitingToDepart = leaveInfo != null
                && leaveInfo.departureInTicks() > DOOR_CLOSE_LEAD_TICKS;
            float leaveSpeed = speed;
            if (!(stillWaitingToDepart && leaveSpeed < DOOR_CLOSE_DEPART_SPEED_BPS)) {
                state.arrivedStation = null;
                state.stoppedSinceTick = 0;
                if (!state.doorCloseFired && state.doorStopReached
                        && leaveSpeed >= DOOR_CLOSE_DEPART_SPEED_BPS) {
                    fireDoorClose(server, state, from, trainName, train.id, announceNext, terminal,
                        lineName, platformFor(from), "train leaving", leaveSpeed, -1L, leaveInfo);
                }
                state.doorCloseFired = false;
                state.doorStopReached = false;
                state.doorDepartureAtTick = 0;
                AnnouncementContext ctx = AnnouncementContext.builder()
                    .trainName(trainName).trainId(train.id)
                    .currentStation(from).nextStation(announceNext).terminal(terminal)
                    .line(lineName).platform(platformFor(from))
                    .put("has_next", announceNext.isEmpty() ? "" : "1")
                    .build();
                announce(server, from, AnnouncementType.DEPARTURE, ctx);
                StationUplinkManager.reportEvent(from, "departing", trainName);
            }
        }

        // --- Signal wait / delay ---------------------------------------------
        state.signalWaitCooldown--;
        state.scheduleWaitCooldown--;
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    private static MutableComponent describeAnnouncement(AnnouncementType type, String stationName,
                                                         AnnouncementContext ctx) {
        MutableComponent sb = Component.translatable("create_stationbroadcast.log.auto",
            type.displayName(), stationName);
        appendCtx(sb, "create_stationbroadcast.log.train", ctx.has("train_name_raw") ? ctx.get("train_name_raw") : ctx.get("train_name"));
        appendCtx(sb, "create_stationbroadcast.log.line", ctx.get("line"));
        appendCtx(sb, "create_stationbroadcast.log.platform", ctx.get("platform"));
        appendCtx(sb, "create_stationbroadcast.log.next_station", ctx.get("next_station"));
        appendCtx(sb, "create_stationbroadcast.log.delay", ctx.get("delay_minutes"));
        appendCtx(sb, "create_stationbroadcast.log.trigger", ctx.get("trigger"));
        return sb;
    }

    private static void appendCtx(MutableComponent sb, String labelKey, String value) {
        if (value == null || value.isBlank()) return;
        sb.append(Component.literal(" · "))
            .append(Component.translatable(labelKey, value.trim()));
    }

    private void announce(MinecraftServer server, String stationName,
                          AnnouncementType type, AnnouncementContext ctx) {
        if (stationName == null || stationName.isBlank()) return;
        if (!TemplateManager.INSTANCE.isEnabled(stationName, type)) return;

        List<String> tokens;
        if (isStationMappedType(type) && isFullToken(StationAudioMapping.get(stationName))
                && !RemoteAudioIndexManager.clipsForTokens(List.of(StationAudioMapping.get(stationName))).isEmpty()) {
            tokens = List.of(StationAudioMapping.get(stationName));
        } else {
            tokens = TemplateManager.INSTANCE.buildTokens(stationName, type, withAudioCodes(ctx));
        }
        if (tokens == null || tokens.isEmpty()) return;
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.size() < tokens.size()) {
            java.util.Set<String> missing = new java.util.LinkedHashSet<>(tokens);
            missing.removeAll(audioSources.keySet());
            String rawTrain = ctx.has("train_name_raw") ? ctx.get("train_name_raw") : ctx.get("train_name");
            for (String token : missing) {
                LOGGER.debug("TrainBroadcast missing audio {} @ {} train={} token={} similar-audio={}",
                    type.displayNameString(), stationName, rawTrain, token,
                    RemoteAudioIndexManager.similarTokens(token, 8));
            }
        }

        long startMs = System.currentTimeMillis();
        long maxTicks = Math.max(200L, 200L + (long) tokens.size() * ASSUMED_CLIP_TICKS);
        long session = NEXT_SESSION.getAndIncrement();
        boolean hallAllowed = isHallAllowed(type);
        List<SpeakerBlockEntity> speakers = new ArrayList<>(SpeakerRegistry.getSpeakersFor(stationName));
        if (hallAllowed) {
            for (SpeakerBlockEntity hall : SpeakerRegistry.getHallSpeakersFor(stationName)) {
                if (!speakers.contains(hall))
                    speakers.add(hall);
            }
        } else {
            speakers.removeIf(SpeakerBlockEntity::isHallSpeaker);
        }
        if (type == AnnouncementType.DOOR_CLOSE) {
            LOGGER.debug("TrainBroadcast door-close cue @ {} tokens={} audioSources={} speakers={}",
                stationName, tokens, audioSources.size(), speakers.size());
        }
        int priority = priorityOf(type);
        float master = 1.0F;
        if (!speakers.isEmpty()
                && speakers.get(0).getLevel() instanceof net.minecraft.server.level.ServerLevel speakerLevel)
            master = BroadcastHostRegistry.masterVolumeFor(speakerLevel, stationName);
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;

        // 同一站只要有音箱正在播相同优先级，就把整条播报一起排队，
        // 避免出现“部分音箱立刻播、部分音箱稍后播”导致后一条抢到前面。
        boolean equalBusy = false;
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted())
                continue;
            int busyPriority = speaker.isPlayingAudio()
                ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
            if (busyPriority == priority) {
                equalBusy = true;
                break;
            }
        }
        if (equalBusy) {
            int queued = 0;
            for (SpeakerBlockEntity speaker : speakers) {
                if (speaker.isMuted())
                    continue;
                int busyPriority = speaker.isPlayingAudio()
                    ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
                if (busyPriority > priority)
                    continue;
                if (speaker.enqueuePlayback(session, tokens, type.displayNameString(), stationName,
                        audioSources, baseVolume * speaker.getVolume(), priority))
                    queued++;
            }
            if (queued > 0) {
                BroadcastLog.add(stationName, describeAnnouncement(type, stationName, ctx)
                    .append(Component.translatable("create_stationbroadcast.log.queued")));
                LOGGER.debug("TrainBroadcast same-priority announcement queued {} @ {} queued={}",
                    type.displayNameString(), stationName, queued);
                return;
            }
            LOGGER.debug("TrainBroadcast same-priority queue full, skipping {} @ {}",
                type.displayNameString(), stationName);
            return;
        }

        List<SpeakerBlockEntity> allowed = new ArrayList<>(speakers.size());
        int blocked = 0;
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted())
                continue;
            int busyPriority = speaker.isPlayingAudio()
                ? speaker.getActivePriority() : speaker.getPendingPlaybackPriority();
            if (busyPriority > priority) {
                blocked++;
                continue;
            }
            allowed.add(speaker);
        }
        if (allowed.isEmpty()) {
            if (blocked > 0) {
                LOGGER.debug("TrainBroadcast skipping auto announcement {} @ {}: higher-priority broadcast playing blocked={}",
                    type.displayNameString(), stationName, blocked);
                return;
            }
            BroadcastLog.add(stationName, describeAnnouncement(type, stationName, ctx));
            DeferredAnnouncements.add(session, stationName, type.displayNameString(), tokens, audioSources,
                priority, startMs, startMs + maxTicks * 50L, hallAllowed);
            LOGGER.debug("TrainBroadcast no listeners in area, registered for deferred playback {} @ {} tokens={}",
                type.displayNameString(), stationName, tokens);
            return;
        }
        speakers = SpeakerRegistry.limitTargets(allowed);
        DeferredAnnouncements.add(session, stationName, type.displayNameString(), tokens, audioSources,
            priority, startMs, startMs + maxTicks * 50L, hallAllowed);
        BroadcastLog.add(stationName, describeAnnouncement(type, stationName, ctx));
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, type.displayNameString(), stationName, audioSources, startMs,
                baseVolume * speaker.getVolume(), priority);
        }

        ActiveBroadcast broadcast = new ActiveBroadcast(
            session, tokens, audioSources,
            baseVolume,
            TrainBroadcastConfig.PITCH.get().floatValue(),
            speakers, startMs,
            maxTicks * 50L);
        broadcasts.put(broadcast.session, broadcast);
    }

    /** 大厅音箱参与播报的类型：进站预告、延误信息。 */
    private static boolean isHallAllowed(AnnouncementType type) {
        return type == AnnouncementType.APPROACHING || type == AnnouncementType.DELAY_SIGNAL;
    }

    private static int priorityOf(AnnouncementType type) {
        return switch (type) {
            case ARRIVAL, ARRIVAL_TERMINAL, DEPARTURE, DOOR_CLOSE, DERAILMENT -> 3;
            case APPROACHING -> 2;
            case DELAY_SIGNAL, CANCELLED, SIGNAL_WAIT, SCHEDULE_WAIT, SCHEDULE_COMPLETE, SCHEDULE_MESSAGE,
                 TRANSIT_STATUS, END_OF_TRACKS, TRACK_OBSERVER, WAYPOINT -> 1;
        };
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    private void tickBroadcasts(MinecraftServer server) {
        if (broadcasts.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<Long, ActiveBroadcast>> it = broadcasts.entrySet().iterator();
        while (it.hasNext()) {
            ActiveBroadcast broadcast = it.next().getValue();
            broadcast.refresh(now);
            if (broadcast.expired(now)) {
                it.remove();
                for (SpeakerBlockEntity speaker : broadcast.speakers) {
                    if (speaker.getActiveSession() == broadcast.session)
                        speaker.clearActivePlayback();
                }
            }
        }
    }

    private static final class ActiveBroadcast {

        final long session;
        final List<String> tokens;
        final Map<String, PlayAnnouncementPacket.AudioSource> audioSources;
        final float volume;
        final float pitch;
        final List<SpeakerBlockEntity> speakers;
        final long startMs;
        long maxMs;

        ActiveBroadcast(long session, List<String> tokens, Map<String, PlayAnnouncementPacket.AudioSource> audioSources, float volume, float pitch,
                        List<SpeakerBlockEntity> speakers, long startMs, long maxMs) {
            this.session = session;
            this.tokens = tokens;
            this.audioSources = audioSources;
            this.volume = volume;
            this.pitch = pitch;
            this.speakers = speakers;
            this.startMs = startMs;
            this.maxMs = maxMs;
        }

        void refresh(long now) {
            long elapsed = now - this.startMs;
            if (elapsed >= BROADCAST_HARD_LIMIT_MS)
                return;
            if (this.maxMs - elapsed > BROADCAST_RENEW_LEAD_MS)
                return;
            if (!SpeakerEvents.anyTracking(this.session))
                return;
            this.maxMs = Math.min(BROADCAST_HARD_LIMIT_MS, elapsed + BROADCAST_RENEW_WINDOW_MS);
        }

        boolean expired(long now) {
            return now - this.startMs > this.maxMs;
        }
    }

    private static boolean isStationMappedType(AnnouncementType type) {
        return type == AnnouncementType.ARRIVAL
            || type == AnnouncementType.ARRIVAL_TERMINAL
            || type == AnnouncementType.APPROACHING
            || type == AnnouncementType.DEPARTURE;
    }

    private static boolean isFullToken(String token) {
        if (token == null || token.isBlank()) return false;
        String value = token.trim().toLowerCase(java.util.Locale.ROOT);
        return value.startsWith("ch-") || value.startsWith("ja-");
    }

    public static AnnouncementContext withAudioCodes(AnnouncementContext ctx) {
        AnnouncementContext.Builder builder = ctx.copy();
        for (String key : new String[]{"current_station", "next_station", "terminal"})
            builder.put(key, audioCode(ctx.get(key)));
        return builder.build();
    }

    private static final java.util.regex.Pattern STATION_CODE_IN_NAME =
        java.util.regex.Pattern.compile("(?i)[a-z]{1,4}(?:-\\d+)+");

    private static final java.util.regex.Pattern PLATFORM_SUFFIX =
        java.util.regex.Pattern.compile("\\s+\\d+$");
    private static final java.util.regex.Pattern TRAILING_NUMBER =
        java.util.regex.Pattern.compile("(\\d+)(?!.*\\d)");

    private static String audioCode(String stationName) {
        if (stationName == null || stationName.isBlank()) return "";
        String mapped = StationAudioMapping.get(stationName);
        if (mapped != null && !mapped.isBlank() && !isFullToken(mapped))
            return expandStationCode(mapped.trim());
        java.util.regex.Matcher matcher = STATION_CODE_IN_NAME.matcher(stationName);
        if (matcher.find())
            return expandStationCode(matcher.group());
        String trimmed = PLATFORM_SUFFIX.matcher(stationName.trim()).replaceFirst("").trim();
        int space = trimmed.indexOf(' ');
        return space > 0 ? trimmed.substring(0, space) : trimmed;
    }

    private static String expandStationCode(String code) {
        if (code == null || code.isBlank() || !STATION_CODE_IN_NAME.matcher(code).matches())
            return code;
        return RemoteAudioIndexManager.fullStationCode(code);
    }

    private static String pickStation(GlobalStation current, GlobalStation destination, String terminal) {
        if (current != null) return current.name;
        if (destination != null) return destination.name;
        return terminal;
    }

    private static DoorStopInfo doorStopInfo(JourneySnapshot journey, String currentStation) {
        if (journey == null)
            return null;
        try {
            long crnNow = RailwayBackendApi.getCurrentTime();

            StopSnapshot stop = null;
            StopSnapshot fallback = null;
            if (currentStation != null && !currentStation.isBlank()) {
                long bestRemaining = Long.MAX_VALUE;
                for (StopSnapshot candidate : journey.stops()) {
                    if (!sameStation(candidate.stationName(), currentStation))
                        continue;
                    if (journey.visitStateOf(candidate) == StopVisitState.CURRENT) {
                        stop = candidate;
                        break;
                    }
                    StopTimes times = pickTimes(candidate);
                    long remaining = times != null ? times.departureIn(crnNow)
                        : Long.MAX_VALUE;
                    if (remaining > 0 && remaining < bestRemaining) {
                        bestRemaining = remaining;
                        fallback = candidate;
                    }
                    if (fallback == null)
                        fallback = candidate;
                }
                if (stop == null)
                    stop = fallback;
            }
            if (stop == null)
                stop = journey.currentStop().orElse(null);
            if (stop == null)
                return null;

            StopTimes times = pickTimes(stop);
            if (times == null || !times.isKnown())
                return null;
            return new DoorStopInfo(
                stop.stationName(),
                times.departureIn(crnNow),
                times.stayDuration(),
                stop.realtime() != null && stop.realtime().isKnown(),
                stop.dwellDurationTicks());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static StopTimes pickTimes(StopSnapshot stop) {
        StopTimes realtime = stop.realtime();
        if (realtime != null && realtime.isKnown())
            return realtime;
        StopTimes scheduled = stop.scheduled();
        return scheduled != null && scheduled.isKnown() ? scheduled : null;
    }

    private static boolean sameStation(String a, String b) {
        if (a == null || b == null)
            return false;
        String na = normalizeStation(a);
        String nb = normalizeStation(b);
        return !na.isEmpty() && na.equals(nb);
    }

    private static String normalizeStation(String name) {
        return PLATFORM_SUFFIX.matcher(name.trim()).replaceFirst("").toLowerCase(java.util.Locale.ROOT);
    }

    private void fireDoorClose(MinecraftServer server, TrainState state, String stationName,
                               String trainName, UUID trainId, String next, String terminal,
                               String lineName, String platform, String reason,
                               float speed, long dwellTicks, DoorStopInfo info) {
        state.doorCloseFired = true;
        LOGGER.debug("TrainBroadcast door-close cue @ {} train={} trigger={} stopped-ticks={} speed={} lock-depart-in={}tick crn-depart-in={}tick planned-stay={}tick realtime={}",
            stationName, trainName, reason, dwellTicks,
            String.format(java.util.Locale.ROOT, "%.2f", speed),
            state.doorDepartureAtTick > 0 ? (state.doorDepartureAtTick - server.getTickCount()) : 0L,
            info == null ? -1L : info.departureInTicks(),
            info == null ? -1L : info.stayTicks(),
            info == null ? "-" : info.realtime());
        AnnouncementContext ctx = AnnouncementContext.builder()
            .trainName(trainName).trainId(trainId)
            .currentStation(stationName).nextStation(next).terminal(terminal)
            .line(lineName).platform(platform)
            .put("trigger", reason)
            .build();
        announce(server, stationName, AnnouncementType.DOOR_CLOSE, ctx);
    }

    private static float trainSpeedBps(Train train, TrainPositionSnapshot position) {
        if (position != null)
            return (float) (Math.abs(position.speed()) * 20.0);
        return (float) (Math.abs(train.speed) * 20.0);
    }

    private record DoorStopInfo(String station, long departureInTicks, long stayTicks,
                                boolean realtime, long dwellDurationTicks) {
    }

    private static int arrivalEtaSeconds(JourneySnapshot journey, Train train,
                                         TrainPositionSnapshot position) {
        if (journey == null)
            return -1;
        try {
            long now = RailwayBackendApi.getCurrentTime();
            int timeSeconds = -1;
            StopSnapshot target = journey.currentStop()
                .orElseGet(() -> journey.upcomingStops().stream().findFirst().orElse(null));
            if (target != null) {
                var realtime = target.realtime();
                long remaining = realtime != null && realtime.isKnown()
                    ? realtime.arrivalIn(now)
                    : target.scheduled().arrivalIn(now);
                if (remaining > 0)
                    timeSeconds = (int) Math.min(86_400L, remaining / 20L);
            }
            if (timeSeconds >= 0)
                return timeSeconds;

            if (position != null && position.isMoving()) {
                double perSecond = Math.abs(position.speed()) * 20.0;
                if (perSecond > 0.5 && position.distanceToNextStop() > 0)
                    return (int) (position.distanceToNextStop() / perSecond);
            }
            return -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static TrainSnapshot crnSnapshot(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getTrain(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JourneySnapshot crnJourney(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getJourney(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static TrainPositionSnapshot crnPosition(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getPosition(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String platformFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "1";
        java.util.regex.Matcher matcher = TRAILING_NUMBER.matcher(stationName);
        if (!matcher.find())
            return "1";
        String digits = stripLeadingZeros(matcher.group(1));
        return digits.isEmpty() ? "1" : digits;
    }

    private static String stripLeadingZeros(String digits) {
        int start = 0;
        while (start < digits.length() - 1 && digits.charAt(start) == '0')
            start++;
        return digits.substring(start);
    }

    // ------------------------------------------------------------------
    // ------------------------------------------------------------------

    private static String getTerminal(Train train) {
        if (train == null || train.runtime == null || train.runtime.schedule == null)
            return "";
        String last = "";
        for (ScheduleEntry e : train.runtime.schedule.entries) {
            if (e.instruction instanceof DestinationInstruction di) {
                String n = di.getFilter().replace("*", "").trim();
                if (!n.isEmpty()) last = n;
            }
        }
        return last;
    }

    private static String getNext(Train train, GlobalStation dest, String excluded) {
        if (dest != null && (excluded == null || !dest.name.equals(excluded)))
            return dest.name;
        if (train == null || train.runtime == null || train.runtime.schedule == null)
            return "";
        Schedule s = train.runtime.schedule;
        if (s.entries.isEmpty()) return "";
        int idx = train.runtime.currentEntry;
        for (int i = 1; i <= s.entries.size(); i++) {
            int j = (idx + i) % s.entries.size();
            ScheduleEntry e = s.entries.get(j);
            if (e.instruction instanceof DestinationInstruction di) {
                String n = di.getFilter().replace("*", "").trim();
                if (!n.isEmpty() && (excluded == null || !n.equals(excluded)))
                    return n;
            }
        }
        return "";
    }

    private static final class TrainState {
        UUID approachedStation;
        String arrivedStation;
        boolean wasCancelled;
        boolean wasDerailed;
        boolean endOfTracksFired;
        boolean pathLost;
        boolean scheduleCompleteFired;
        boolean doorCloseFired;
        boolean doorStopReached;
        long doorDepartureAtTick;
        int arrivedAtTick;
        int stoppedSinceTick;
        int delayCooldown;
        int lastDelayMinutes;
        int signalWaitCooldown = 6000;
        int scheduleWaitCooldown = 6000;
    }
}
