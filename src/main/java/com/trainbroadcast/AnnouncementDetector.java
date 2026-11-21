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
import de.mrjulsen.crn.api.core.snapshot.TrainSnapshot;
import de.mrjulsen.crn.api.core.snapshot.StopSnapshot;

import com.trainbroadcast.announcement.AnnouncementContext;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;
import com.trainbroadcast.announcement.StationUplinkManager;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.server.MinecraftServer;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Server-side detector: walks all Create trains each tick and fires any of the
 * 14 announcement types. Announcements are routed through the
 * {@link TemplateManager} so pack authors can override templates per type and
 * per station, using any of the placeholders in {@link AnnouncementContext}.
 *
 * <p>Each {@code TrainState} tracks per-train flags / cooldowns so no event is
 * spammed repeatedly inside the same station visit.
 */
public class AnnouncementDetector implements RailwayBackendListener {

    /** Upper bound (ticks) assumed for one clip when the server cannot probe its real length. */
    private static final long ASSUMED_CLIP_TICKS = 30L * 20L;
    /** Monotonic broadcast id shared by every packet of one announcement. */
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1L);
    /** 在计划发车前多少毫秒播放关门提示。 */
    private static final long DOOR_CLOSE_LEAD_MS = 10_000L;

    private final Map<UUID, TrainState> states = new HashMap<>();
    /** Broadcasts that are still playing, keyed by session id, for late-joiner re-sync. */
    private final Map<Long, ActiveBroadcast> broadcasts = new HashMap<>();

    @Override
    public void onDelaysChanged(TrainSnapshot train) {
        if (train == null) return;
        
        TrainState state = states.computeIfAbsent(train.trainId(), id -> new TrainState());
        
        int minutes = (int)(train.currentDelay() / 60); // Assuming currentDelay() is in seconds
        if (minutes < 1) return; // Ignore very minor delays
        
        // Anti-spam cooldown
        if (state.delayCooldown > 0) return;
        state.delayCooldown = TrainBroadcastConfig.DELAY_COOLDOWN_TICKS.get();
        
        String terminal = train.destinationText();
        String next = train.nextStation() != null ? train.nextStation().name() : terminal;
        String trainName = train.trainName();

        String lineName = train.hasLine() ? train.line().nameOr("") : "";
        String platform = crnPlatform(train);

        AnnouncementContext ctx = AnnouncementContext.builder()
            .trainName(trainName).trainId(train.trainId())
            .currentStation("")
            .nextStation(next != null ? next : "").terminal(terminal != null ? terminal : "")
            .line(lineName).platform(platform)
            .delayMinutes(minutes).delayReason("signal")
            .build();
            
        // Because we don't have ServerLevel easily, we fall back to finding a player or Server instance
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            String announceAt = next != null && !next.isEmpty() ? next : terminal;
            if (announceAt != null && !announceAt.isEmpty()) {
                announce(server, announceAt, AnnouncementType.DELAY_SIGNAL, ctx);
                StationUplinkManager.reportEvent(announceAt, "delayed", trainName);
            }
        }
    }
    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server == null || server.getPlayerList().getPlayerCount() == 0)
            return;

        for (Train train : Create.RAILWAYS.trains.values()) {
            if (train == null) continue;
            TrainState state = states.computeIfAbsent(train.id, id -> new TrainState());
            tickTrain(server, train, state);
        }

        tickBroadcasts(server);
    }

    private void tickTrain(MinecraftServer server, Train train, TrainState state) {
        if (train.graph == null) return;
        boolean haveSchedule = train.runtime != null && train.runtime.schedule != null;

        GlobalStation destination = train.navigation != null ? train.navigation.destination : null;
        GlobalStation current = train.getCurrentStation();
        String terminal = getTerminal(train);
        String next = getNext(train, destination);
        String trainName = train.name == null ? train.id.toString() : train.name.getString();

        // 站台号 / 线路：模板里的 {platform}、{line} 之前一直没有填充，
        // 渲染出来的 "ja-"、"ch-" 这类空 token 在音频库里不存在，所以不播。
        TrainSnapshot crn = crnSnapshot(train);
        String lineName = crn != null && crn.hasLine() ? crn.line().nameOr("") : "";
        String platform = crnPlatform(crn);
        if (crn != null && crn.destination() != null && crn.destination().isKnown()) {
            String destName = crn.destination().name();
            if (destName != null && !destName.isBlank())
                terminal = destName;
        }
        // 线路名缺失时按参考做法从站码取第一段（CE-01 → CE）
        if (lineName.isBlank()) {
            String code = current != null ? current.name : terminal;
            int dash = code == null ? -1 : code.indexOf('-');
            if (dash > 0)
                lineName = code.substring(0, dash);
        }
        // “下一站”必须以 CRN 的 nextStation 为准，并且不能等于当前停靠站，
        // 否则列车刚进站时 {next_station} 会错误地播成本站。
        if (crn != null) {
            StationRef crnNext = crn.nextStation();
            if (crnNext != null && crnNext.isKnown()) {
                String nextName = crnNext.name();
                if (nextName != null && !nextName.isBlank()
                        && (current == null || !nextName.equals(current.name)))
                    next = nextName;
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

        // --- Door close (played shortly BEFORE the train departs) ------------
        if (current != null) {
            if (!state.doorCloseFired) {
                long remaining = departureRemainingMs(train);
                if (remaining >= 0 && remaining <= DOOR_CLOSE_LEAD_MS) {
                    state.doorCloseFired = true;
                    AnnouncementContext ctx = AnnouncementContext.builder()
                        .trainName(trainName).trainId(train.id)
                        .currentStation(current.name).nextStation(next).terminal(terminal)
                        .line(lineName).platform(platform)
                        .build();
                    announce(server, current.name, AnnouncementType.DOOR_CLOSE, ctx);
                }
            }
        } else {
            state.doorCloseFired = false;
        }

        // --- Schedule condition dwell / schedule message ----------------------
        Schedule schedule = train.runtime.schedule;
        int curEntryIdx = train.runtime.currentEntry;
        if (curEntryIdx >= 0 && curEntryIdx < schedule.entries.size()) {
            ScheduleEntry entry = schedule.entries.get(curEntryIdx);
            boolean waitingForCondition = !entry.conditions.isEmpty()
                && current != null
                && train.navigation != null;

            if (waitingForCondition) {
                state.scheduleWaitTicks++;
                int threshold = TrainBroadcastConfig.SCHEDULE_WAIT_TICKS.get();
                if (state.scheduleWaitTicks == threshold && threshold > 0) {
                    AnnouncementContext ctx = AnnouncementContext.builder()
                        .trainName(trainName).trainId(train.id)
                        .currentStation(current.name).nextStation(next).terminal(terminal)
                        .line(lineName).platform(platform)
                        .delayMinutes(Math.max(1, state.scheduleWaitTicks / 1200))
                        .build();
                    announce(server, current.name, AnnouncementType.SCHEDULE_WAIT, ctx);
                }
            } else {
                state.scheduleWaitTicks = 0;
            }
        }

        // --- Schedule complete (non-cyclic schedule finished last entry) ------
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
        double approachDistance = TrainBroadcastConfig.APPROACH_DISTANCE.get();
        if (destination != null
                && train.navigation != null
                && train.navigation.distanceToDestination > 0
                && train.navigation.distanceToDestination <= approachDistance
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
            state.approachedStation = null;
            AnnouncementContext.Builder cb = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(current.name).nextStation(next).terminal(terminal)
                .line(lineName).platform(platform);
            boolean isTerminal = terminal.equals(current.name) || next.isEmpty();
            announce(server, current.name,
                isTerminal ? AnnouncementType.ARRIVAL_TERMINAL : AnnouncementType.ARRIVAL,
                cb.build());
            StationUplinkManager.reportEvent(current.name, "arrived", trainName);
        }

        // --- Departure --------------------------------------------------------
        if (current == null && state.arrivedStation != null) {
            String from = state.arrivedStation;
            state.arrivedStation = null;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(from).nextStation(next).terminal(terminal)
                .line(lineName).platform(platform)
                .build();
            announce(server, from, AnnouncementType.DEPARTURE, ctx);
            StationUplinkManager.reportEvent(from, "departing", trainName);
        }

        // --- Signal wait / delay ---------------------------------------------
        // (暂时禁用：waitingForSignal 字段类型 Pair 需要 catnip Ponder 依赖，
        //  等待后续版本适配后恢复)
        state.signalWaitCooldown--;
        state.scheduleWaitCooldown--;
        /*
        if (train.navigation != null && train.navigation.waitingForSignal != null) {
            int waitTicks = train.navigation.ticksWaitingForSignal;
            // First threshold: signal-wait informational
            int swThreshold = TrainBroadcastConfig.SIGNAL_WAIT_TICKS.get();
            if (waitTicks == swThreshold && swThreshold > 0 && state.signalWaitCooldown <= 0) {
                state.signalWaitCooldown = TrainBroadcastConfig.EVENT_COOLDOWN_TICKS.get();
                AnnouncementContext ctx = AnnouncementContext.builder()
                    .trainName(trainName).trainId(train.id)
                    .currentStation(current != null ? current.name : "")
                    .nextStation(next).terminal(terminal)
                    .delayMinutes(Math.max(1, waitTicks / 1200))
                    .delayReason("signal")
                    .build();
                announce(server, pickStation(current, destination, terminal),
                    AnnouncementType.SIGNAL_WAIT, ctx);
            }
            // Second threshold: formal delay announcement (delay_cooldown applied)
            int delayThreshold = TrainBroadcastConfig.DELAY_WAIT_TICKS.get();
            if (waitTicks >= delayThreshold && delayThreshold > 0
                    && state.delayCooldown <= 0) {
                state.delayCooldown = TrainBroadcastConfig.DELAY_COOLDOWN_TICKS.get();
                int minutes = Math.max(1, Math.min(9, waitTicks / 1200));
                AnnouncementContext ctx = AnnouncementContext.builder()
                    .trainName(trainName).trainId(train.id)
                    .currentStation(current != null ? current.name : "")
                    .nextStation(next).terminal(terminal)
                    .delayMinutes(minutes).delayReason("signal")
                    .build();
                announce(server, pickStation(current, destination, terminal),
                    AnnouncementType.DELAY_SIGNAL, ctx);
            }
        }
        */
    }

    // ------------------------------------------------------------------
    // Announcement dispatch (same speaker-based routing as before, but
    // now resolves templates through TemplateManager + context).
    // ------------------------------------------------------------------

    private void announce(MinecraftServer server, String stationName,
                          AnnouncementType type, AnnouncementContext ctx) {
        if (stationName == null || stationName.isBlank()) return;

        // 站点音频映射：值是完整 token（ch-/ja- 开头）时整段替换；
        // 否则视为站码，用它替换模板里的站名占位符，让 {terminal}/{next_station} 能命中音频。
        List<String> tokens;
        if (isStationMappedType(type) && isFullToken(StationAudioMapping.get(stationName))
                && !RemoteAudioIndexManager.clipsForTokens(List.of(StationAudioMapping.get(stationName))).isEmpty()) {
            tokens = List.of(StationAudioMapping.get(stationName));
        } else {
            tokens = TemplateManager.INSTANCE.buildTokens(stationName, type, withAudioCodes(ctx));
        }
        if (tokens == null || tokens.isEmpty()) return;
        BroadcastLog.add("自动播报 " + type.name() + " @ " + stationName);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));

        long startMs = System.currentTimeMillis();
        List<SpeakerBlockEntity> speakers = SpeakerRegistry.getSpeakersFor(stationName);
        // 总输出推子直接参与最终音量：取管理该站点的主机总音量
        float master = 1.0F;
        if (!speakers.isEmpty()
                && speakers.get(0).getLevel() instanceof net.minecraft.server.level.ServerLevel speakerLevel)
            master = BroadcastHostRegistry.masterVolumeFor(speakerLevel, stationName);
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        long session = NEXT_SESSION.getAndIncrement();
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, audioSources, startMs,
                baseVolume * speaker.getVolume());
        }

        long now = server.getTickCount();
        ActiveBroadcast broadcast = new ActiveBroadcast(
            session, tokens, audioSources,
            baseVolume,
            TrainBroadcastConfig.PITCH.get().floatValue(),
            speakers, now,
            Math.max(20L, (long) tokens.size() * ASSUMED_CLIP_TICKS));
        broadcasts.put(broadcast.session, broadcast);
    }

    // ------------------------------------------------------------------
    // Server timeline: keep a playing broadcast alive long enough for the
    // per-tick listening logic in {@link SpeakerEvents} to drive volume.
    // 玩家听到的声音完全由 SpeakerEvents 负责，这里不再重复下发播放包。
    // ------------------------------------------------------------------

    /** Drops expired broadcasts so the speakers stop reporting as active. */
    private void tickBroadcasts(MinecraftServer server) {
        if (broadcasts.isEmpty()) return;
        long now = server.getTickCount();
        Iterator<Map.Entry<Long, ActiveBroadcast>> it = broadcasts.entrySet().iterator();
        while (it.hasNext()) {
            ActiveBroadcast broadcast = it.next().getValue();
            if (broadcast.expired(now)) {
                it.remove();
                for (SpeakerBlockEntity speaker : broadcast.speakers) {
                    if (speaker.getActiveSession() == broadcast.session)
                        speaker.clearActivePlayback();
                }
            }
        }
    }

    /** One announcement in flight, as seen by the server. */
    private static final class ActiveBroadcast {

        final long session;
        final List<String> tokens;
        final Map<String, PlayAnnouncementPacket.AudioSource> audioSources;
        final float volume;
        final float pitch;
        /** Speakers relaying this announcement; empty means the global fallback. */
        final List<SpeakerBlockEntity> speakers;
        final long startTick;
        final long maxTicks;

        ActiveBroadcast(long session, List<String> tokens, Map<String, PlayAnnouncementPacket.AudioSource> audioSources, float volume, float pitch,
                        List<SpeakerBlockEntity> speakers, long startTick, long maxTicks) {
            this.session = session;
            this.tokens = tokens;
            this.audioSources = audioSources;
            this.volume = volume;
            this.pitch = pitch;
            this.speakers = speakers;
            this.startTick = startTick;
            this.maxTicks = maxTicks;
        }

        boolean expired(long now) {
            return now - this.startTick > this.maxTicks;
        }
    }

    /** 只有“站点播报”类事件才使用站点音频映射。 */
    private static boolean isStationMappedType(AnnouncementType type) {
        return type == AnnouncementType.ARRIVAL
            || type == AnnouncementType.ARRIVAL_TERMINAL
            || type == AnnouncementType.APPROACHING
            || type == AnnouncementType.DEPARTURE;
    }

    /** 映射值是否是完整音频 token（带 ch-/ja- 语言前缀）。 */
    private static boolean isFullToken(String token) {
        if (token == null || token.isBlank()) return false;
        String value = token.trim().toLowerCase(java.util.Locale.ROOT);
        return value.startsWith("ch-") || value.startsWith("ja-");
    }

    /** 把模板里的站名占位符替换成配置的站码（如有）。 */
    private static AnnouncementContext withAudioCodes(AnnouncementContext ctx) {
        AnnouncementContext.Builder builder = ctx.copy();
        for (String key : new String[]{"current_station", "next_station", "terminal"})
            builder.put(key, audioCode(ctx.get(key)));
        return builder.build();
    }

    private static String audioCode(String stationName) {
        if (stationName == null || stationName.isBlank()) return "";
        String mapped = StationAudioMapping.get(stationName);
        if (mapped == null || mapped.isBlank()) return stationName;
        // 完整 token（ch-/ja- 开头）走整段替换，不作为站名使用
        if (isFullToken(mapped)) return stationName;
        return mapped.trim();
    }

    private static String pickStation(GlobalStation current, GlobalStation destination, String terminal) {
        if (current != null) return current.name;
        if (destination != null) return destination.name;
        return terminal;
    }

    /** 距离计划发车还剩多少毫秒；CRN 数据不可用时返回 -1。 */
    private static long departureRemainingMs(Train train) {
        try {
            if (!RailwayBackendApi.isActive())
                return -1;
            var journey = RailwayBackendApi.getJourney(train.id);
            if (journey.isEmpty())
                return -1;
            var stop = journey.get().currentStop();
            if (stop.isEmpty())
                return -1;
            var times = stop.get().realtime();
            if (times == null || !times.isKnown())
                times = stop.get().scheduled();
            if (times == null)
                return -1;
            return times.departureIn(RailwayBackendApi.getCurrentTime());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 读取 CRN 快照；后端未启用或没跟踪该列车时返回 null。 */
    private static TrainSnapshot crnSnapshot(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getTrain(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 站台号：优先当前停靠站，否则下一站；与参考实现一致，取数字并兜底 1。 */
    private static String crnPlatform(TrainSnapshot snap) {
        if (snap == null) return "1";
        String p = platformOf(snap.currentStation());
        if (!p.isEmpty()) return p;
        p = platformOf(snap.nextStation());
        if (!p.isEmpty()) return p;
        return "1";
    }

    private static String platformOf(StationRef ref) {
        if (ref == null || !ref.hasPlatform()) return "";
        String p = ref.platform();
        if (p == null) return "";
        String digits = p.replaceAll("[^0-9]", "");
        return digits;
    }

    // ------------------------------------------------------------------
    // Schedule helpers (kept in sync with the original implementation)
    // ------------------------------------------------------------------

    private static String getTerminal(Train train) {
        String last = "";
        for (String name : destinations(train))
            if (!name.isEmpty()) last = name;
        return last;
    }

    private static String getNext(Train train, GlobalStation dest) {
        GlobalStation current = train.getCurrentStation();
        String currentName = current == null ? null : current.name;
        // 导航目标可能与当前站相同（刚进站），这时要往后找真正的一站。
        if (dest != null && (currentName == null || !dest.name.equals(currentName)))
            return dest.name;
        if (train == null || train.runtime == null || train.runtime.schedule == null)
            return "";
        Schedule s = train.runtime.schedule;
        List<String> names = destinations(train);
        if (names.isEmpty()) return "";
        int idx = train.runtime.currentEntry;
        for (int i = 1; i <= s.entries.size(); i++) {
            int j = (idx + i) % s.entries.size();
            ScheduleEntry e = s.entries.get(j);
            if (e.instruction instanceof DestinationInstruction di) {
                String n = di.getFilter().replace("*", "").trim();
                if (!n.isEmpty() && (currentName == null || !n.equals(currentName)))
                    return n;
            }
        }
        return "";
    }

    private static List<String> destinations(Train train) {
        List<String> names = new ArrayList<>();
        if (train == null || train.runtime == null || train.runtime.schedule == null)
            return names;
        Schedule s = train.runtime.schedule;
        for (ScheduleEntry e : s.entries) {
            if (e.instruction instanceof DestinationInstruction di) {
                String n = di.getFilter().replace("*", "").trim();
                if (!n.isEmpty()) names.add(n);
            }
        }
        return names;
    }

    /** Per-train state. */
    private static final class TrainState {
        UUID approachedStation;
        String arrivedStation;
        boolean wasDerailed;
        boolean endOfTracksFired;
        boolean pathLost;
        boolean scheduleCompleteFired;
        boolean doorCloseFired;
        int scheduleWaitTicks;
        int delayCooldown;
        int signalWaitCooldown = 6000;
        int scheduleWaitCooldown = 6000;
    }
}
