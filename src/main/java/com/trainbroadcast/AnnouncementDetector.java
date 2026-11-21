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

    private static final org.slf4j.Logger LOGGER =
        com.mojang.logging.LogUtils.getLogger();

    /** Upper bound (ticks) assumed for one clip when the server cannot probe its real length. */
    private static final long ASSUMED_CLIP_TICKS = 5L * 20L;
    /** Monotonic broadcast id shared by every packet of one announcement. */
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1L);
    /** 在计划发车前多少毫秒播放关门提示。 */
    private static final long DOOR_CLOSE_LEAD_MS = 5_000L;
    /** 后端轮询可能直接跨过 5 秒窗口，允许在发车后的一小段时间内补播。 */
    private static final long DOOR_CLOSE_GRACE_MS = 15_000L;
    /** 到站后至少等待多少 tick 才允许播放关门提示（避免刚进站就播）。 */
    private static final int DOOR_CLOSE_SETTLE_TICKS = 60;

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

        // {line} 统一取站码首段（CE-01 → CE），取不到时再用 CRN 线路名
        String codeSource = next != null && !next.isBlank() ? next : terminal;
        String lineName = "";
        int dash = codeSource == null ? -1 : codeSource.indexOf('-');
        if (dash > 0)
            lineName = codeSource.substring(0, dash);
        if (lineName.isBlank() && train.hasLine())
            lineName = train.line().nameOr("");
        String platform = platformFor(next != null && !next.isEmpty() ? next : terminal);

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
        // 当前站；已经离站时用“刚离开的站”，避免 {next_station} 播成刚离开的那一站
        String currentName = current != null ? current.name : state.arrivedStation;
        String terminal = getTerminal(train);
        String next = getNext(train, destination, currentName);
        String trainName = train.name == null ? train.id.toString() : train.name.getString();

        // 站台号 / 线路：模板里的 {platform}、{line} 之前一直没有填充，
        // 渲染出来的 "ja-"、"ch-" 这类空 token 在音频库里不存在，所以不播。
        TrainSnapshot crn = crnSnapshot(train);
        if (crn != null && crn.destination() != null && crn.destination().isKnown()) {
            String destName = crn.destination().name();
            if (destName != null && !destName.isBlank())
                terminal = destName;
        }
        // 音频库按线路代码命名（ch-CE / ja-CE），所以优先从站码取第一段（CE-01 → CE）
        String lineName = "";
        String code = currentName != null ? currentName : terminal;
        int dash = code == null ? -1 : code.indexOf('-');
        if (dash > 0)
            lineName = code.substring(0, dash);
        if (lineName.isBlank() && crn != null && crn.hasLine())
            lineName = crn.line().nameOr("");
        // “下一站”必须以 CRN 的 nextStation 为准，并且不能等于当前站/刚离开的站，
        // 否则列车刚进站或刚发车时 {next_station} 会错误地播成本站。
        if (crn != null) {
            StationRef crnNext = crn.nextStation();
            if (crnNext != null && crnNext.isKnown()) {
                String nextName = crnNext.name();
                if (nextName != null && !nextName.isBlank()
                        && (currentName == null || !nextName.equals(currentName)))
                    next = nextName;
            }
        }
        // 站台号从站点编号推断（CK-03 → 3）；进站预告用目的地，其余用当前站
        String platformStation = current != null ? current.name
            : destination != null ? destination.name : terminal;
        String platform = platformFor(platformStation);

        // “下一站”为空、等于当前站或等于终点站时不再播报（对应参考实现的终点站分支），
        // 避免出现“开往 X … 下一站 X”这种同一站播两遍的情况。
        String announceNext = next == null ? "" : next;
        if (announceNext.equals(currentName) || announceNext.equals(terminal))
            announceNext = "";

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
            boolean settled = state.arrivedAtTick > 0
                && server.getTickCount() - state.arrivedAtTick >= DOOR_CLOSE_SETTLE_TICKS;
            long remaining = settled ? departureRemainingMs(train) : -1L;
            float speed = settled ? trainSpeedBps(train) : 0.0F;
            if (settled && !state.doorCloseFired) {
                // 必须真实看到发车倒计时从 > LEAN 降到 <= LEAN 才播。
                // 有些时刻表里 CRN 的发车时间等于到站时间（发车倒计时一直是 0），
                // 只看 remaining 会在刚进站时立刻误播关门提示。
                boolean countingDown = state.lastDepartureRemaining > DOOR_CLOSE_LEAD_MS
                    && remaining <= DOOR_CLOSE_LEAD_MS
                    && remaining > -DOOR_CLOSE_GRACE_MS;
                // 发车时间数据不可用时，退化为“停稳后重新起步”的那一刻补播，
                // 保证关门提示不会因为拿不到时刻表而完全不响。
                boolean startingMove = state.lastStationSpeed < 0.05F && speed > 0.2F;
                if (countingDown || startingMove) {
                    state.doorCloseFired = true;
                    AnnouncementContext ctx = AnnouncementContext.builder()
                        .trainName(trainName).trainId(train.id)
                        .currentStation(current.name).nextStation(next).terminal(terminal)
                        .line(lineName).platform(platform)
                        .build();
                    announce(server, current.name, AnnouncementType.DOOR_CLOSE, ctx);
                }
            }
            state.lastDepartureRemaining = remaining;
            state.lastStationSpeed = speed;
        } else {
            // 离开站台后的“补播”与状态复位放在下面的 Departure 分支，
            // 否则这里先清掉 doorCloseFired 会导致关门提示重复播放。
            state.arrivedAtTick = 0;
            state.lastDepartureRemaining = -1L;
            state.lastStationSpeed = 0.0F;
        }

        // --- Schedule condition dwell ----------------------------------------
        // “时刻表等待”广播已按要求取消：停站等待发车不再播报任何内容。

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
        // 以「预计到站秒数」为准（和参考实现一样按 ETA 触发），
        // 只有拿不到 ETA 时才退回距离判断，避免在远处就开播。
        boolean approaching;
        int etaSeconds = arrivalEtaSeconds(train);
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
        // 到达广播已按需求关闭，只记录状态（发车播报依赖 arrivedStation）
        if (current != null && state.arrivedStation == null) {
            state.arrivedStation = current.name;
            state.arrivedAtTick = server.getTickCount();
            // 不要在这里清空 approachedStation：列车停站/刚起步时导航终点仍是本站，
            // 清空后进站预告会在关门前后再次触发，播出“站台…线路名…线路名”。
            StationUplinkManager.reportEvent(current.name, "arrived", trainName);
        }

        // --- Departure --------------------------------------------------------
        if (current == null && state.arrivedStation != null) {
            String from = state.arrivedStation;
            state.arrivedStation = null;
            // 一直没等到发车倒计时/起步信号就离开了站台：在确认离站时补播一次关门提示
            if (!state.doorCloseFired) {
                state.doorCloseFired = true;
                AnnouncementContext doorCtx = AnnouncementContext.builder()
                    .trainName(trainName).trainId(train.id)
                    .currentStation(from).nextStation(announceNext).terminal(terminal)
                    .line(lineName).platform(platformFor(from))
                    .build();
                announce(server, from, AnnouncementType.DOOR_CLOSE, doorCtx);
            }
            state.doorCloseFired = false;
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(trainName).trainId(train.id)
                .currentStation(from).nextStation(announceNext).terminal(terminal)
                .line(lineName).platform(platformFor(from))
                .put("has_next", announceNext.isEmpty() ? "" : "1")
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
        // 先尊重模板开关：否则“整站录音”的映射分支会绕过 enabled 配置继续播放。
        if (!TemplateManager.INSTANCE.isEnabled(stationName, type)) return;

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
        if (type == AnnouncementType.DOOR_CLOSE) {
            LOGGER.info("TrainBroadcast 关门提示 @ {} tokens={} audioSources={} speakers={}",
                stationName, tokens, audioSources.size(), speakers.size());
        }
        // 总输出推子直接参与最终音量：取管理该站点的主机总音量
        float master = 1.0F;
        if (!speakers.isEmpty()
                && speakers.get(0).getLevel() instanceof net.minecraft.server.level.ServerLevel speakerLevel)
            master = BroadcastHostRegistry.masterVolumeFor(speakerLevel, stationName);
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        long session = NEXT_SESSION.getAndIncrement();
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, type.displayName(), stationName, audioSources, startMs,
                baseVolume * speaker.getVolume());
        }

        long now = server.getTickCount();
        ActiveBroadcast broadcast = new ActiveBroadcast(
            session, tokens, audioSources,
            baseVolume,
            TrainBroadcastConfig.PITCH.get().floatValue(),
            speakers, now,
            Math.max(20L, 60L + (long) tokens.size() * ASSUMED_CLIP_TICKS));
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
    public static AnnouncementContext withAudioCodes(AnnouncementContext ctx) {
        AnnouncementContext.Builder builder = ctx.copy();
        for (String key : new String[]{"current_station", "next_station", "terminal"})
            builder.put(key, audioCode(ctx.get(key)));
        return builder.build();
    }

    /** 站名里可识别的站码：CK-02 / CE-13 / CH-01 这类。 */
    private static final java.util.regex.Pattern STATION_CODE_IN_NAME =
        java.util.regex.Pattern.compile("(?i)[a-z]{1,4}(?:-\\d+)+");

    private static String audioCode(String stationName) {
        if (stationName == null || stationName.isBlank()) return "";
        String mapped = StationAudioMapping.get(stationName);
        if (mapped != null && !mapped.isBlank() && !isFullToken(mapped))
            return expandStationCode(mapped.trim());
        // Create 站名常带站台后缀（"CK-02 1"），必须取站码：
        // 否则 " 1" 会被模板引擎按空格拆成独立 token，播报时多出一个数字。
        java.util.regex.Matcher matcher = STATION_CODE_IN_NAME.matcher(stationName);
        if (matcher.find())
            return expandStationCode(matcher.group());
        String trimmed = stationName.trim().replaceAll("\\s+\\d+$", "").trim();
        int space = trimmed.indexOf(' ');
        return space > 0 ? trimmed.substring(0, space) : trimmed;
    }

    /**
     * 把站码补全为音频索引里的完整站码（CK-02 → CK-02/HC-01），
     * 让模板渲染出的 token 与音频文件全名精确匹配。
     */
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

    /** 列车当前速度（格/秒）；后端不可用时返回 0。 */
    private static float trainSpeedBps(Train train) {
        try {
            if (!RailwayBackendApi.isActive())
                return 0.0F;
            var positionOpt = RailwayBackendApi.getPosition(train.id);
            if (positionOpt.isEmpty())
                return 0.0F;
            return (float) (Math.abs(positionOpt.get().speed()) * 20.0);
        } catch (Throwable ignored) {
            return 0.0F;
        }
    }

    /**
     * 预计还有多少秒到下一站；CRN 没有数据时返回 -1。
     *
     * <p>优先用 CRN 的实时到站倒计时（没有实时数据时退回计划时间），
     * 再拿「剩余距离 ÷ 当前速度」做兜底与下限校验，取较大值，
     * 避免数据滞后时出现过早的进站预告。
     */
    private static int arrivalEtaSeconds(Train train) {
        try {
            if (!RailwayBackendApi.isActive())
                return -1;
            var journeyOpt = RailwayBackendApi.getJourney(train.id);
            if (journeyOpt.isEmpty())
                return -1;
            long now = RailwayBackendApi.getCurrentTime();
            int timeSeconds = -1;
            var nextStop = journeyOpt.get().nextStop();
            if (nextStop.isPresent()) {
                var realtime = nextStop.get().realtime();
                long remaining = realtime != null && realtime.isKnown()
                    ? realtime.arrivalIn(now)
                    : nextStop.get().scheduled().arrivalIn(now);
                if (remaining > 0)
                    timeSeconds = (int) Math.min(86_400L, remaining / 1000L);
            }
            int distanceSeconds = -1;
            var positionOpt = RailwayBackendApi.getPosition(train.id);
            if (positionOpt.isPresent() && positionOpt.get().isMoving()) {
                var position = positionOpt.get();
                double perSecond = Math.abs(position.speed()) * 20.0;
                if (perSecond > 0.5 && position.distanceToNextStop() > 0)
                    distanceSeconds = (int) (position.distanceToNextStop() / perSecond);
            }
            if (timeSeconds < 0) return distanceSeconds;
            if (distanceSeconds < 0) return timeSeconds;
            return Math.max(timeSeconds, distanceSeconds);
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

    /** 站台号：从站点编号里取最后一段数字（CK-03 → 3，CK-03-HC-01 → 1）；取不到时用 1。 */
    private static String platformFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "1";
        java.util.regex.Matcher matcher =
            java.util.regex.Pattern.compile("(\\d+)(?!.*\\d)").matcher(stationName);
        if (!matcher.find())
            return "1";
        String digits = matcher.group(1).replaceFirst("^0+(?!$)", "");
        return digits.isEmpty() ? "1" : digits;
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

    private static String getNext(Train train, GlobalStation dest, String excluded) {
        // 导航目标可能与当前站相同（刚进站/刚发车），这时要往后找真正的一站。
        if (dest != null && (excluded == null || !dest.name.equals(excluded)))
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
                if (!n.isEmpty() && (excluded == null || !n.equals(excluded)))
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
        int arrivedAtTick;
        /** 上一 tick 看到的“距计划发车剩余毫秒”，用于确认发车倒计时确实在走。 */
        long lastDepartureRemaining = -1L;
        /** 上一 tick 的列车速度（格/秒），用于检测停稳后重新起步。 */
        float lastStationSpeed;
        int delayCooldown;
        int signalWaitCooldown = 6000;
        int scheduleWaitCooldown = 6000;
    }
}
