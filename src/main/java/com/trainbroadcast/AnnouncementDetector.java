package com.trainbroadcast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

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
        
        AnnouncementContext ctx = AnnouncementContext.builder()
            .trainName(trainName).trainId(train.trainId())
            .currentStation("")
            .nextStation(next != null ? next : "").terminal(terminal != null ? terminal : "")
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

        // --- Derailment -------------------------------------------------------
        if (train.derailed != state.wasDerailed) {
            state.wasDerailed = train.derailed;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(current != null ? current.name : terminal)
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
                    .customText(noPath ? "lost" : "recovered")
                    .build();
                announce(server, pickStation(current, destination, terminal),
                    AnnouncementType.TRANSIT_STATUS, ctx);
            }
        }

        if (!haveSchedule || train.runtime.paused) return;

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
                .currentStation(current.name).nextStation(next).terminal(terminal);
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
        List<String> tokens = TemplateManager.INSTANCE.buildTokens(stationName, type, ctx);
        if (tokens == null || tokens.isEmpty()) return;
        // 站点音频映射优先（仅对进站/发车等站点播报生效）
        if (isStationMappedType(type)) {
            String mapped = com.trainbroadcast.StationAudioMapping.get(stationName);
            if (mapped != null && !mapped.isEmpty()
                    && !RemoteAudioIndexManager.clipsForTokens(List.of(mapped)).isEmpty())
                tokens = List.of(mapped);
        }
        BroadcastLog.add("自动播报 " + type.name() + " @ " + stationName);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));

        long startMs = System.currentTimeMillis();
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue();
        List<SpeakerBlockEntity> speakers = SpeakerRegistry.getSpeakersFor(stationName);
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

        retarget(server, broadcast, now);
    }

    // ------------------------------------------------------------------
    // Server timeline: keep a playing broadcast alive so players that only
    // enter a speaker's coverage box halfway through are re-synced to the
    // matching position instead of hearing it from the top.
    // ------------------------------------------------------------------

    /** Drops expired broadcasts and re-syncs players whose coverage changed. */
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
                continue;
            }
            retarget(server, broadcast, now);
        }
    }

    /**
     * Sends the broadcast to every player that can now hear it but has not been
     * sent this session yet (with the current timeline offset), and forgets the
     * ones that left the coverage.
     */
    private void retarget(MinecraftServer server, ActiveBroadcast broadcast, long now) {
        float elapsed = broadcast.elapsedSeconds(now);
        Set<UUID> listeners = new HashSet<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!broadcast.canHear(player)) continue;
            listeners.add(player.getUUID());
            if (broadcast.receivers.add(player.getUUID()))
                PacketDistributor.sendToPlayer(player, broadcast.packetFor(player, elapsed));
        }
        broadcast.receivers.retainAll(listeners);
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
        final Set<UUID> receivers = new HashSet<>();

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

        float elapsedSeconds(long now) {
            return (now - this.startTick) / 20.0F;
        }

        boolean canHear(ServerPlayer player) {
            if (this.speakers.isEmpty()) return true;
            return nearestSpeaker(player) != null;
        }

        /** 听觉范围内权重最高的音箱（矩形范围，靠近边缘时衰减）。 */
        private SpeakerBlockEntity nearestSpeaker(ServerPlayer player) {
            SpeakerBlockEntity nearest = null;
            float best = 0.0F;
            for (SpeakerBlockEntity speaker : this.speakers) {
                if (speaker.getLevel() != player.level())
                    continue;
                float factor = speaker.hearingFactor(player.getX(), player.getY(), player.getZ());
                if (factor > best) {
                    nearest = speaker;
                    best = factor;
                }
            }
            return nearest;
        }

        PlayAnnouncementPacket packetFor(ServerPlayer player, float elapsed) {
            SpeakerBlockEntity speaker = nearestSpeaker(player);
            if (speaker != null) {
                var pos = speaker.getBlockPos();
                float factor = speaker.hearingFactor(player.getX(), player.getY(), player.getZ());
                return new PlayAnnouncementPacket(this.session, this.tokens,
                    this.volume * speaker.getVolume() * factor, this.pitch,
                    true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsed,
                    this.audioSources);
            }
            // No speaker covers this player: fall back to a global, non-positional
            // broadcast so the mod stays usable without speaker placement.
            return new PlayAnnouncementPacket(this.session, this.tokens, this.volume, this.pitch,
                false, 0.0, 0.0, 0.0, elapsed, this.audioSources);
        }
    }

    /** 只有“站点播报”类事件才使用站点音频映射。 */
    private static boolean isStationMappedType(AnnouncementType type) {
        return type == AnnouncementType.ARRIVAL
            || type == AnnouncementType.ARRIVAL_TERMINAL
            || type == AnnouncementType.APPROACHING
            || type == AnnouncementType.DEPARTURE;
    }

    private static String pickStation(GlobalStation current, GlobalStation destination, String terminal) {
        if (current != null) return current.name;
        if (destination != null) return destination.name;
        return terminal;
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
        if (dest != null) return dest.name;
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
                if (!n.isEmpty()) return n;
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
        int scheduleWaitTicks;
        int delayCooldown;
        int signalWaitCooldown = 6000;
        int scheduleWaitCooldown = 6000;
    }
}
