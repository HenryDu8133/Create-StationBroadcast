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
    private static final long ASSUMED_CLIP_TICKS = 15L * 20L;
    /** 估算时长到点后，仍有客户端在跟播时每次续期延长的时间。 */
    private static final long BROADCAST_RENEW_WINDOW_MS = 60_000L;
    /** 续期硬上限：再长也不会把“正在播放”状态无限挂下去。 */
    private static final long BROADCAST_HARD_LIMIT_MS = 10 * 60 * 1000L;
    /** 估算时长到期前多久开始续期。 */
    private static final long BROADCAST_RENEW_LEAD_MS = 15_000L;
    /** Monotonic broadcast id shared by every packet of one announcement. */
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1L);
    /** 有发车倒计时时，提前多少 tick（1 tick = 1/20 秒）播关门提示。13 秒 = 260 tick。 */
    private static final long DOOR_CLOSE_LEAD_TICKS = 260L;
    /** 到站后至少停稳多少 tick 才允许播放关门提示（避免刚进站就播）。 */
    private static final int DOOR_CLOSE_SETTLE_TICKS = 60;
    /** 判定“列车已停稳”的速度阈值（格/秒）。 */
    private static final float DOOR_CLOSE_STOP_SPEED_BPS = 0.1F;
    /** 判定“列车开始发车”的速度阈值（格/秒）。 */
    private static final float DOOR_CLOSE_DEPART_SPEED_BPS = 0.5F;
    /** 时刻表里的停站时长至少要这么久（tick），倒计时才可信（否则视为“到站即走”）。 */
    private static final long DOOR_CLOSE_MIN_STAY_TICKS = 200L;
    /**
     * 检测间隔（tick）。1 tick = 20 Hz，2 tick = 10 Hz：
     * 关门提示的判定窗口有 260 tick 余量，10 Hz 完全够用，
     * 但能把每列车每 tick 的 CRN 查询量直接减半。
     */
    private static final int DETECT_INTERVAL_TICKS = 2;
    /** 每隔多少个检测轮次清理一次已消失列车的历史状态，避免长时间运行后无限增长。 */
    private static final int STATE_PRUNE_INTERVAL = 300;

    private final Map<UUID, TrainState> states = new HashMap<>();
    /** Broadcasts that are still playing, keyed by session id, for late-joiner re-sync. */
    private final Map<Long, ActiveBroadcast> broadcasts = new HashMap<>();
    private int tickCounter;
    private int pruneCounter = STATE_PRUNE_INTERVAL;

    @Override
    public void onDelaysChanged(TrainSnapshot train) {
        if (train == null) return;
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        // CRN 的回调线程不保证是服务端主线程：涉及方块实体 / 发包时必须切回主线程，
        // 否则会和区块线程/网络线程产生数据竞争（表现为随机卡顿或不同步）。
        if (server.isSameThread())
            handleDelay(server, train);
        else
            server.execute(() -> handleDelay(server, train));
    }

    private void handleDelay(MinecraftServer server, TrainSnapshot train) {
        TrainState state = states.computeIfAbsent(train.trainId(), id -> new TrainState());
        
        // CRN 的时间单位是 tick（20 tick = 1 秒），1200 tick = 1 分钟
        int minutes = (int) (train.currentDelay() / 1200);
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

        String announceAt = next != null && !next.isEmpty() ? next : terminal;
        if (announceAt != null && !announceAt.isEmpty()) {
            announce(server, announceAt, AnnouncementType.DELAY_SIGNAL, ctx);
            StationUplinkManager.reportEvent(announceAt, "delayed", trainName);
        }
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server == null)
            return;
        if (++this.tickCounter < DETECT_INTERVAL_TICKS)
            return;
        this.tickCounter = 0;

        // 即使没有玩家在线也要推进过期清理，否则最后一场播报会一直挂在“播放中”。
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
    }

    /** 服务器停止 / 换存档时清空所有列车状态与在播记录。 */
    public void clear() {
        states.clear();
        broadcasts.clear();
        DeferredAnnouncements.clear();
        tickCounter = 0;
        pruneCounter = STATE_PRUNE_INTERVAL;
    }

    private void tickTrain(MinecraftServer server, Train train, TrainState state) {
        if (train.graph == null) return;
        boolean haveSchedule = train.runtime != null && train.runtime.schedule != null;

        long now = server.getTickCount();
        // 每列车每轮只向 CRN 取一次列车快照；行程/位置快照等到确认有激活时刻表后再取，
        // 避免给无时刻表或已暂停的列车做无谓查询。
        TrainSnapshot crn = crnSnapshot(train);

        GlobalStation destination = train.navigation != null ? train.navigation.destination : null;
        GlobalStation current = train.getCurrentStation();
        // 当前站；已经离站时用“刚离开的站”，避免 {next_station} 播成刚离开的那一站
        String currentName = current != null ? current.name : state.arrivedStation;
        String terminal = getTerminal(train);
        String next = getNext(train, destination, currentName);
        String trainName = train.name == null ? train.id.toString() : train.name.getString();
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

        // 只有在跑时刻表时才需要行程/位置快照，且每轮只取一次，由关门/到站/ETA 共用。
        JourneySnapshot journey = crnJourney(train);
        TrainPositionSnapshot position = crnPosition(train);
        float speed = trainSpeedBps(train, position);

        // --- Door close chime ------------------------------------------------
        // 触发条件：
        // 1) 到站时锁定本次停靠的发车时刻，发车前 5 秒（100 tick）播；
        // 2) 拿不到可信时刻表时，列车真正起步（速度从 0 升起来）时播；
        // 3) 都错过时，在离站那一刻补播一次（通过站未停稳则不播）。
        if (current != null) {
            long dwellTicks = state.arrivedAtTick > 0 ? now - state.arrivedAtTick : -1L;
            boolean stopped = speed < DOOR_CLOSE_STOP_SPEED_BPS;

            // 到站时按站名锁定本次停靠：CRN 的 currentStop 会在列车真正离站前
            // 就切到下一站，不能再靠它算倒计时。只接受“刚进站、还有完整停站时长”
            // 的时刻表，晚点车（发车时间已经过去）不锁定，改走离站兜底。
            DoorStopInfo info = doorStopInfo(journey, current.name);
            if (info != null && info.stayTicks() >= DOOR_CLOSE_MIN_STAY_TICKS) {
                long impliedDeparture = now + info.departureInTicks();
                boolean fullDwellAhead = info.departureInTicks() >= Math.round(info.stayTicks() * 0.8);
                if (state.doorDepartureAtTick <= 0 && info.departureInTicks() > 0 && fullDwellAhead) {
                    state.doorDepartureAtTick = impliedDeparture;
                } else if (state.doorDepartureAtTick > 0 && fullDwellAhead
                        && impliedDeparture > state.doorDepartureAtTick + DOOR_CLOSE_LEAD_TICKS) {
                    // 停站被延长（等待条件/晚点），跟随更新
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
                        lineName, platform, "时刻表倒计时", speed, dwellTicks, info);
                }
            } else {
                long stoppedTicks = state.stoppedSinceTick > 0 ? now - state.stoppedSinceTick : 0L;
                // 速度重新起来 = 车门已关、列车正在发车。
                // 已经锁定可信发车时刻时只走倒计时分支，避免列车进站途中短暂停车后
                // 再次起步被误判成发车，提前播一次关门提示。
                if (!state.doorCloseFired
                        && state.doorDepartureAtTick <= 0
                        && stoppedTicks >= DOOR_CLOSE_SETTLE_TICKS
                        && speed >= DOOR_CLOSE_DEPART_SPEED_BPS) {
                    fireDoorClose(server, state, current.name, trainName, train.id, next, terminal,
                        lineName, platform, "列车起步", speed, dwellTicks, info);
                }
                state.stoppedSinceTick = 0;
            }
        } else {
            // 不在这里清 doorCloseFired：离站分支还要用它判断本次停靠是否已经播过。
            state.arrivedAtTick = 0;
            state.stoppedSinceTick = 0;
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
        // 到达广播已按需求关闭，只记录状态（发车播报依赖 arrivedStation）
        if (current != null && state.arrivedStation == null) {
            state.arrivedStation = current.name;
            state.arrivedAtTick = (int) now;
            state.stoppedSinceTick = 0;
            state.doorCloseFired = false;
            state.doorStopReached = false;
            state.doorDepartureAtTick = 0;
            // 记录 CRN 时刻表里这一站的实际数据，方便核对关门提示时机
            DoorStopInfo info = doorStopInfo(journey, current.name);
            LOGGER.debug("TrainBroadcast 到站 @ {} 车次={} CRN停靠={} 时刻表发车剩余={}tick 计划停站={}tick 实时={}",
                current.name, trainName,
                info == null ? "无" : info.station(),
                info == null ? -1L : info.departureInTicks(),
                info == null ? -1L : info.stayTicks(),
                info == null ? "-" : info.realtime());
            // 不要在这里清空 approachedStation：列车停站/刚起步时导航终点仍是本站，
            // 清空后进站预告会在关门前后再次触发，播出“站台…线路名…线路名”。
            StationUplinkManager.reportEvent(current.name, "arrived", trainName);
        }

        // --- Departure --------------------------------------------------------
        if (current == null && state.arrivedStation != null) {
            String from = state.arrivedStation;
            // CRN 的 current 偶尔会在列车仍停站时短暂变为 null。若时刻表仍显示
            // “还有很久才发车”，且列车没有起步，就当作还在停站，保持状态不动，
            // 避免提前补播关门提示并在之后重复播放。
            DoorStopInfo leaveInfo = doorStopInfo(journey, from);
            boolean stillWaitingToDepart = leaveInfo != null
                && leaveInfo.departureInTicks() > DOOR_CLOSE_LEAD_TICKS;
            float leaveSpeed = speed;
            if (!(stillWaitingToDepart && leaveSpeed < DOOR_CLOSE_DEPART_SPEED_BPS)) {
                state.arrivedStation = null;
                state.stoppedSinceTick = 0;
                // 兜底：时刻表拿不到可信倒计时、也没捕捉到起步速度时，
                // 在列车离站这一刻补播一次关门提示（本次停靠确实停稳过才播）。
                if (!state.doorCloseFired && state.doorStopReached
                        && leaveSpeed >= DOOR_CLOSE_DEPART_SPEED_BPS) {
                    fireDoorClose(server, state, from, trainName, train.id, announceNext, terminal,
                        lineName, platformFor(from), "列车离站", leaveSpeed, -1L, leaveInfo);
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

    /** 写进「广播日志」的一行摘要：带上 CRN 的车次、线路、站台、下一站、触发原因。 */
    private static String describeAnnouncement(AnnouncementType type, String stationName,
                                               AnnouncementContext ctx) {
        StringBuilder sb = new StringBuilder("自动播报 ")
            .append(type.displayName()).append(" @ ").append(stationName);
        appendCtx(sb, "车次", ctx.has("train_name_raw") ? ctx.get("train_name_raw") : ctx.get("train_name"));
        appendCtx(sb, "线路", ctx.get("line"));
        appendCtx(sb, "站台", ctx.get("platform"));
        appendCtx(sb, "下一站", ctx.get("next_station"));
        appendCtx(sb, "晚点", ctx.get("delay_minutes"));
        appendCtx(sb, "触发", ctx.get("trigger"));
        return sb.toString();
    }

    private static void appendCtx(StringBuilder sb, String label, String value) {
        if (value == null || value.isBlank()) return;
        sb.append(' ').append(label).append('=').append(value.trim());
    }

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
        // 对齐到音频索引里的实际文件名（车次名带空格/引号等也能命中）
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);

        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        // 缺少音频的 token 会被客户端静默跳过；日志里点名并列出索引里的相近音频，
        // 方便确认到底是“车次名对不上”还是“音频库确实没有”。
        if (audioSources.size() < tokens.size()) {
            java.util.Set<String> missing = new java.util.LinkedHashSet<>(tokens);
            missing.removeAll(audioSources.keySet());
            String rawTrain = ctx.has("train_name_raw") ? ctx.get("train_name_raw") : ctx.get("train_name");
            for (String token : missing) {
                LOGGER.debug("TrainBroadcast 缺少音频 {} @ {} 车次={} token={} 相近音频={}",
                    type.displayName(), stationName, rawTrain, token,
                    RemoteAudioIndexManager.similarTokens(token, 8));
            }
        }

        long startMs = System.currentTimeMillis();
        // 预计时长：在这段时间内走进区域的玩家会按当前进度接上播报
        long maxTicks = Math.max(200L, 200L + (long) tokens.size() * ASSUMED_CLIP_TICKS);
        long session = NEXT_SESSION.getAndIncrement();
        boolean hallAllowed = type == AnnouncementType.APPROACHING;
        List<SpeakerBlockEntity> speakers = new ArrayList<>(SpeakerRegistry.getSpeakersFor(stationName));
        // 大厅区域只参与进近（进站预告）播报；大厅按主机编号分区，只取本站在用的大厅音箱
        if (type == AnnouncementType.APPROACHING) {
            for (SpeakerBlockEntity hall : SpeakerRegistry.getHallSpeakersFor(stationName)) {
                if (!speakers.contains(hall))
                    speakers.add(hall);
            }
        } else {
            // 同时绑定了站点与大厅的音箱也要排除，否则大厅会收到关门等播报
            speakers.removeIf(SpeakerBlockEntity::isHallSpeaker);
        }
        if (type == AnnouncementType.DOOR_CLOSE) {
            LOGGER.debug("TrainBroadcast 关门提示 @ {} tokens={} audioSources={} speakers={}",
                stationName, tokens, audioSources.size(), speakers.size());
        }
        // 正在播放相同或更高优先级内容时不打断它（例如手动紧急广播）
        int priority = priorityOf(type);
        List<SpeakerBlockEntity> allowed = new ArrayList<>(speakers.size());
        int blocked = 0;
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker.isMuted())
                continue;
            if (speaker.isPlayingAudio() && speaker.getActivePriority() >= priority) {
                blocked++;
                continue;
            }
            allowed.add(speaker);
        }
        if (allowed.isEmpty()) {
            if (blocked > 0) {
                LOGGER.debug("TrainBroadcast 跳过自动播报 {} @ {}：正在播放相同或更高优先级广播 blocked={}",
                    type.displayName(), stationName, blocked);
                return;
            }
            // 目标区域的音箱区块还没加载（附近没有玩家）：登记待补播，
            // 等有人走进来、区块加载后按当前进度接上。
            BroadcastLog.add(stationName, describeAnnouncement(type, stationName, ctx));
            DeferredAnnouncements.add(session, stationName, type.displayName(), tokens, audioSources,
                priority, startMs, startMs + maxTicks * 50L, hallAllowed);
            LOGGER.debug("TrainBroadcast 区域暂无人收听，已登记待补播 {} @ {} tokens={}",
                type.displayName(), stationName, tokens);
            return;
        }
        speakers = allowed;
        // 现在有人收听也照样登记：若播放途中听众全部离开导致区块卸载，
        // 之后重新进入的人仍能按进度接着听。
        DeferredAnnouncements.add(session, stationName, type.displayName(), tokens, audioSources,
            priority, startMs, startMs + maxTicks * 50L, hallAllowed);
        BroadcastLog.add(stationName, describeAnnouncement(type, stationName, ctx));
        // 总输出推子直接参与最终音量：取管理该站点的主机总音量
        float master = 1.0F;
        if (!speakers.isEmpty()
                && speakers.get(0).getLevel() instanceof net.minecraft.server.level.ServerLevel speakerLevel)
            master = BroadcastHostRegistry.masterVolumeFor(speakerLevel, stationName);
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * master;
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, type.displayName(), stationName, audioSources, startMs,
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

    /** 播报优先级：3 = 到发/关门等强提醒，2 = 进站预告，1 = 延误与运行状态。 */
    private static int priorityOf(AnnouncementType type) {
        return switch (type) {
            case ARRIVAL, ARRIVAL_TERMINAL, DEPARTURE, DOOR_CLOSE, DERAILMENT -> 3;
            case APPROACHING -> 2;
            case DELAY_SIGNAL, SIGNAL_WAIT, SCHEDULE_WAIT, SCHEDULE_COMPLETE, SCHEDULE_MESSAGE,
                 TRANSIT_STATUS, END_OF_TRACKS, TRACK_OBSERVER, WAYPOINT -> 1;
        };
    }

    // ------------------------------------------------------------------
    // Server timeline: keep a playing broadcast alive long enough for the
    // per-tick listening logic in {@link SpeakerEvents} to drive volume.
    // 玩家听到的声音完全由 SpeakerEvents 负责，这里不再重复下发播放包。
    // ------------------------------------------------------------------

    /** Drops expired broadcasts so the speakers stop reporting as active. */
    private void tickBroadcasts(MinecraftServer server) {
        if (broadcasts.isEmpty()) return;
        // 用真实时间而不是游戏刻：服务器 TPS 掉下来时，播报时长不会跟着被拉长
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

    /** One announcement in flight, as seen by the server. */
    private static final class ActiveBroadcast {

        final long session;
        final List<String> tokens;
        final Map<String, PlayAnnouncementPacket.AudioSource> audioSources;
        final float volume;
        final float pitch;
        /** Speakers relaying this announcement; empty means the global fallback. */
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

        /**
         * 估算时长只是兜底：只要还有客户端在跟播（长录音/整段 preset/音乐都比估算长），
         * 就在到期前续期，避免把还在播的音频提前清掉。
         */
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

    /** 末尾站台号（"CK-01 1" 里的 " 1"）与站名最后一段数字。全部预编译，避免每 tick 反复编译正则。 */
    private static final java.util.regex.Pattern PLATFORM_SUFFIX =
        java.util.regex.Pattern.compile("\\s+\\d+$");
    private static final java.util.regex.Pattern TRAILING_NUMBER =
        java.util.regex.Pattern.compile("(\\d+)(?!.*\\d)");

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
        String trimmed = PLATFORM_SUFFIX.matcher(stationName.trim()).replaceFirst("").trim();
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

    /** CRN 时刻表里指定站点的停靠发车信息；拿不到时返回 null。 */
    private static DoorStopInfo doorStopInfo(JourneySnapshot journey, String currentStation) {
        if (journey == null)
            return null;
        try {
            long crnNow = RailwayBackendApi.getCurrentTime();

            // CRN 的 currentStop 会提前切到下一站，所以按站名找本次停靠；
            // 循环时刻表可能多次停同一站，优先 CURRENT，其次取发车最近的那次。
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

    /** 优先实时时刻表，没有实时数据时退回计划时刻表。 */
    private static StopTimes pickTimes(StopSnapshot stop) {
        StopTimes realtime = stop.realtime();
        if (realtime != null && realtime.isKnown())
            return realtime;
        StopTimes scheduled = stop.scheduled();
        return scheduled != null && scheduled.isKnown() ? scheduled : null;
    }

    /** 站名比较：忽略末尾站台号（"CK-01 1" 与 "CK-01" 视为同一站）。 */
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

    /** 关门提示：播放 doorwarn 并记录触发的时刻表数据。 */
    private void fireDoorClose(MinecraftServer server, TrainState state, String stationName,
                               String trainName, UUID trainId, String next, String terminal,
                               String lineName, String platform, String reason,
                               float speed, long dwellTicks, DoorStopInfo info) {
        state.doorCloseFired = true;
        LOGGER.debug("TrainBroadcast 关门提示 @ {} 车次={} 触发={} 停站tick={} 速度={} 锁定发车={}tick CRN发车剩余={}tick 计划停站={}tick 实时={}",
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

    /** 列车当前速度（格/秒）；CRN 位置不可用时退回 Create 的 train.speed。 */
    private static float trainSpeedBps(Train train, TrainPositionSnapshot position) {
        if (position != null)
            return (float) (Math.abs(position.speed()) * 20.0);
        return (float) (Math.abs(train.speed) * 20.0);
    }

    /** 当前停靠站在 CRN 时刻表里的发车数据（时间单位均为 tick）。 */
    private record DoorStopInfo(String station, long departureInTicks, long stayTicks,
                                boolean realtime, long dwellDurationTicks) {
    }

    /**
     * 预计还有多少秒到下一站；CRN 没有数据时返回 -1。
     *
     * <p>优先用 CRN 的实时到站倒计时（没有实时数据时退回计划时间），
     * 再拿「剩余距离 ÷ 当前速度」做兜底与下限校验，取较大值，
     * 避免数据滞后时出现过早的进站预告。
     */
    private static int arrivalEtaSeconds(JourneySnapshot journey, Train train,
                                         TrainPositionSnapshot position) {
        if (journey == null)
            return -1;
        try {
            long now = RailwayBackendApi.getCurrentTime();
            int timeSeconds = -1;
            // 进近目标是“正在接近/即将到达的这一站”。CRN 的下一站是
            // upcomingStops 的第 0 项；直接用 nextStop() 会拿到再下一站，
            // ETA 偏大很多，进近广播就会明显变晚。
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
            // 时刻表是第一优先级；距离估算只在没有时刻表数据时兜底。
            // 不能取两者较大值：距离估算偏大时会把进近广播一直往后拖。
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

    /** 读取 CRN 行程快照；每轮 tickTrain 只调用一次，供关门/到站/ETA 共用。 */
    private static JourneySnapshot crnJourney(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getJourney(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 读取 CRN 位置快照；每轮 tickTrain 只调用一次，供速度/ETA 共用。 */
    private static TrainPositionSnapshot crnPosition(Train train) {
        if (train == null) return null;
        try {
            if (!RailwayBackendApi.isActive()) return null;
            return RailwayBackendApi.getPosition(train.id).orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 站台号：从站点编号里取最后一段数字（CK-03 → 3，CK-03-HC-01 → 1）；取不到时用 1。 */
    private static String platformFor(String stationName) {
        if (stationName == null || stationName.isBlank())
            return "1";
        java.util.regex.Matcher matcher = TRAILING_NUMBER.matcher(stationName);
        if (!matcher.find())
            return "1";
        String digits = stripLeadingZeros(matcher.group(1));
        return digits.isEmpty() ? "1" : digits;
    }

    /** 去掉前导 0（保留一个 0），避免每次调用都编译正则。 */
    private static String stripLeadingZeros(String digits) {
        int start = 0;
        while (start < digits.length() - 1 && digits.charAt(start) == '0')
            start++;
        return digits.substring(start);
    }

    // ------------------------------------------------------------------
    // Schedule helpers (kept in sync with the original implementation)
    // ------------------------------------------------------------------

    private static String getTerminal(Train train) {
        if (train == null || train.runtime == null || train.runtime.schedule == null)
            return "";
        String last = "";
        // 直接遍历时刻表条目，不再每 tick 构造中间 List。
        for (ScheduleEntry e : train.runtime.schedule.entries) {
            if (e.instruction instanceof DestinationInstruction di) {
                String n = di.getFilter().replace("*", "").trim();
                if (!n.isEmpty()) last = n;
            }
        }
        return last;
    }

    private static String getNext(Train train, GlobalStation dest, String excluded) {
        // 导航目标可能与当前站相同（刚进站/刚发车），这时要往后找真正的一站。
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

    /** Per-train state. */
    private static final class TrainState {
        UUID approachedStation;
        String arrivedStation;
        boolean wasDerailed;
        boolean endOfTracksFired;
        boolean pathLost;
        boolean scheduleCompleteFired;
        boolean doorCloseFired;
        /** 本次停靠期间是否真正停稳过（防止通过站也播关门提示）。 */
        boolean doorStopReached;
        /** 本次停靠锁定下来的发车 tick；0 表示没有可信时刻表。 */
        long doorDepartureAtTick;
        int arrivedAtTick;
        /** 列车完全停稳的起始 tick；0 表示当前没有静止。 */
        int stoppedSinceTick;
        int delayCooldown;
        int signalWaitCooldown = 6000;
        int scheduleWaitCooldown = 6000;
    }
}
