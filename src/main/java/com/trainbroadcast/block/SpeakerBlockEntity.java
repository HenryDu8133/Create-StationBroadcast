package com.trainbroadcast.block;

import com.trainbroadcast.DeferredAnnouncements;
import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.SpeakerEvents;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcastConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.trainbroadcast.network.PlayAnnouncementPacket;

public class SpeakerBlockEntity extends BlockEntity {

    private final List<String> boundStations = new ArrayList<>();
    private String customName = "";
    private float volume = 1.0F;
    private boolean muted;
    private int playingTicks;
    private boolean adoptPending;
    /** 是否正在播放站内背景音乐（BGM）：仅用于状态显示，由 BgmManager 每拍同步，不持久化。 */
    private boolean bgmPlaying;

    private long activeSession = -1;
    private List<String> activeTokens = List.of();
    private String activeTitle = "";
    private String activeStation = "";
    private Map<String, PlayAnnouncementPacket.AudioSource> activeAudioSources = Map.of();
    private long playbackStartTime = -1;
    private long activeExpireMs = -1;
    private float activeVolume = 1.0F;
    private int activePriority;
    private static final long ACTIVE_SAFETY_MS = 10 * 60 * 1000L;
    private static final long ACTIVE_RENEW_LEAD_MS = 15_000L;
    private static final long ACTIVE_RENEW_WINDOW_MS = 60_000L;
    private static final int MAX_PENDING = 16;

    /** 同优先级播报排队：当前播报结束后顺延播放。 */
    public record PendingPlayback(long session, List<String> tokens, String title, String station,
                                  Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                  long queuedAtMs, float volume, int priority) {}

    private final java.util.ArrayDeque<PendingPlayback> pendingPlaybacks = new java.util.ArrayDeque<>();
    private static final java.util.concurrent.atomic.AtomicLong PENDING_SESSION =
        new java.util.concurrent.atomic.AtomicLong(3_000_000_000L);

    public SpeakerBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.SPEAKER_BE.get(), pos, state);
    }

    // --- bindings ---

    public String getCustomName() {
        return customName;
    }

    public void setCustomName(String customName) {
        this.customName = customName == null ? "" : customName;
        setChanged();
    }

    public List<String> getBoundStations() {
        return boundStations;
    }

    public float getVolume() {
        return volume;
    }

    public void setVolume(float volume) {
        this.volume = Math.max(0.0F, Math.min(2.0F, volume));
        setChanged();
    }

    public boolean isMuted() {
        return muted;
    }

    public void setMuted(boolean muted) {
        if (this.muted == muted)
            return;
        this.muted = muted;
        if (muted) {
            clearActivePlayback();
            pendingPlaybacks.clear();
        }
        setChanged();
    }

    public void setBoundStations(List<String> stations) {
        boundStations.clear();
        boundStations.addAll(stations);
        if (level != null && !level.isClientSide)
            SpeakerRegistry.refresh(this);
        setChanged();
    }

    public boolean isBoundTo(String stationName) {
        for (String s : boundStations)
            if (s.equalsIgnoreCase(stationName))
                return true;
        return false;
    }

    public boolean isHallSpeaker() {
        for (String station : boundStations)
            if (com.trainbroadcast.StationDirectory.isHallRegion(station))
                return true;
        return false;
    }

    // --- 听觉范围 ---

    public static final double DEFAULT_RANGE_RADIUS = 20.0;

    /** 当前生效的听觉半径（格），来自服务端配置 speaker.range。 */
    public static double rangeRadius() {
        return TrainBroadcastConfig.SPEAKER_RANGE.get();
    }

    public Direction getFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(SpeakerBlock.FACING)
            ? state.getValue(SpeakerBlock.FACING)
            : Direction.NORTH;
    }

    public double distanceSq(double x, double y, double z) {
        double dx = x - (worldPosition.getX() + 0.5);
        double dy = y - (worldPosition.getY() + 0.5);
        double dz = z - (worldPosition.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }

    public float hearingFactor(double x, double y, double z) {
        double radius = rangeRadius();
        return distanceSq(x, y, z) <= radius * radius ? 1.0F : 0.0F;
    }

    // --- playing state ---

    public void triggerPlaying() {
        if (level == null || level.isClientSide)
            return;
        playingTicks = TrainBroadcastConfig.SPEAKER_ACTIVE_TICKS.get();
        if (!getBlockState().getValue(SpeakerBlock.ENABLED))
            level.setBlock(worldPosition, getBlockState().setValue(SpeakerBlock.ENABLED, true), 3);
    }

    public void serverTick() {
        if (level == null)
            return;
        if (adoptPending) {
            adoptPending = false;
            DeferredAnnouncements.adopt(this);
        }
        refreshActiveWindow();
        tickPendingPlayback();
        if (playingTicks <= 0)
            return;
        playingTicks--;
        if (playingTicks == 0 && getBlockState().getValue(SpeakerBlock.ENABLED))
            level.setBlock(worldPosition, getBlockState().setValue(SpeakerBlock.ENABLED, false), 3);
    }

    public boolean enqueuePlayback(long session, List<String> tokens, String title, String station,
                                   Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                   float volume, int priority) {
        if (level == null || level.isClientSide)
            return false;
        // 同一个播报已经在该音箱上播放或排队，避免重复入队
        if (activeSession == session)
            return true;
        for (PendingPlayback pending : pendingPlaybacks)
            if (pending.session() == session)
                return true;
        if (pendingPlaybacks.size() >= MAX_PENDING)
            return false;
        pendingPlaybacks.addLast(new PendingPlayback(session, List.copyOf(tokens),
            title == null ? "" : title, station == null ? "" : station, Map.copyOf(audioSources),
            System.currentTimeMillis(), volume, priority));
        setChanged();
        return true;
    }

    public int getPendingPlaybackCount() {
        return pendingPlaybacks.size();
    }

    /** 队列中待播播报的最高优先级；没有排队时返回 0。 */
    public int getPendingPlaybackPriority() {
        int best = 0;
        for (PendingPlayback pending : pendingPlaybacks)
            best = Math.max(best, pending.priority());
        return best;
    }

    private void tickPendingPlayback() {
        if (pendingPlaybacks.isEmpty())
            return;
        if (activeSession != -1) {
            if (isPlayingAudio())
                return;
            clearActivePlayback();
        }
        PendingPlayback next = pendingPlaybacks.pollFirst();
        if (next == null)
            return;
        triggerPlaying();
        setActivePlayback(PENDING_SESSION.getAndIncrement(), next.tokens(), next.title(), next.station(),
            next.audioSources(), System.currentTimeMillis(), next.volume(), next.priority());
        setChanged();
    }

    private void refreshActiveWindow() {
        if (activeSession == -1)
            return;
        long now = System.currentTimeMillis();
        long hardLimit = playbackStartTime + ACTIVE_SAFETY_MS;
        if (now >= hardLimit) {
            clearActivePlayback();
            return;
        }
        if (activeExpireMs - now > ACTIVE_RENEW_LEAD_MS)
            return;
        if (!SpeakerEvents.anyTracking(activeSession))
            return;
        activeExpireMs = Math.min(hardLimit, now + ACTIVE_RENEW_WINDOW_MS);
    }

    public void setActivePlayback(long session, List<String> tokens, String title, String station,
                                  Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                  long startTime, float volume, int priority) {
        this.activeSession = session;
        this.activeTokens = List.copyOf(tokens);
        this.activeTitle = title == null ? "" : title;
        this.activeStation = station == null ? "" : station;
        this.activeAudioSources = Map.copyOf(audioSources);
        this.playbackStartTime = startTime;
        this.activeExpireMs = startTime + estimatedDurationMs(tokens);
        this.activeVolume = Math.max(0.0F, Math.min(2.0F, volume));
        this.activePriority = Math.max(0, priority);
        if (level != null && !level.isClientSide)
            SpeakerRegistry.markPlaying(this, session);
        setChanged();
    }

    private static long estimatedDurationMs(List<String> tokens) {
        long estimate = 10_000L + Math.max(1, tokens.size()) * 15_000L;
        return Math.min(estimate, ACTIVE_SAFETY_MS);
    }

    public float getActiveVolume() {
        return activeVolume;
    }

    public int getActivePriority() {
        return activePriority;
    }

    public void setActiveVolume(float volume) {
        this.activeVolume = Math.max(0.0F, Math.min(2.0F, volume));
    }

    public void clearActivePlayback() {
        if (this.activeSession == -1)
            return;
        this.activeSession = -1;
        this.activeTokens = List.of();
        this.activeTitle = "";
        this.activeStation = "";
        this.activeAudioSources = Map.of();
        this.playbackStartTime = -1;
        this.activeExpireMs = -1;
        this.activePriority = 0;
        if (level != null && !level.isClientSide)
            SpeakerRegistry.markIdle(this);
        setChanged();
    }

    public long getActiveSession() {
        return activeSession;
    }

    public List<String> getActiveTokens() {
        return activeTokens;
    }

    public String getActiveTitle() {
        return activeTitle;
    }

    public String getActiveStation() {
        return activeStation;
    }

    public Map<String, PlayAnnouncementPacket.AudioSource> getActiveAudioSources() {
        return activeAudioSources;
    }

    public long getPlaybackStartTime() {
        return playbackStartTime;
    }

    public boolean isPlayingAudio() {
        return activeSession != -1 && System.currentTimeMillis() < activeExpireMs;
    }

    /** 是否正在播放背景音乐；与 {@link #isPlayingAudio()} 分开，避免影响播报调度。 */
    public boolean isBgmPlaying() {
        return bgmPlaying;
    }

    public void setBgmPlaying(boolean bgmPlaying) {
        this.bgmPlaying = bgmPlaying;
    }

    // --- lifecycle ---

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) {
            SpeakerRegistry.register(this);
            adoptPending = true;
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null && !level.isClientSide)
            SpeakerRegistry.unregister(this);
    }

    // --- NBT ---

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("CustomName", customName);
        tag.putFloat("Volume", volume);
        tag.putBoolean("Muted", muted);
        ListTag stations = new ListTag();
        for (String s : boundStations)
            stations.add(StringTag.valueOf(s));
        tag.put("BoundStations", stations);
        tag.putInt("PlayingTicks", playingTicks);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        customName = tag.getString("CustomName");
        volume = tag.contains("Volume") ? tag.getFloat("Volume") : 1.0F;
        muted = tag.getBoolean("Muted");
        boundStations.clear();
        ListTag stations = tag.getList("BoundStations", Tag.TAG_STRING);
        for (int i = 0; i < stations.size(); i++)
            boundStations.add(stations.getString(i));
        playingTicks = tag.getInt("PlayingTicks");
        pendingPlaybacks.clear();
        activeSession = -1;
        activeTokens = List.of();
        activeTitle = "";
        activeAudioSources = Map.of();
        playbackStartTime = -1;
        activeExpireMs = -1;
        activePriority = 0;
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        saveAdditional(tag, registries);
        return tag;
    }

    @Override
    public net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket getUpdatePacket() {
        return net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(this);
    }
}
