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

/**
 * Speaker block entity: stores bound station names and the transient "playing"
 * state that drives the red/green LED model swap. Hearing is a rectangle in
 * front of the speaker (see {@link #hearingFactor(double, double, double)}).
 */
public class SpeakerBlockEntity extends BlockEntity {

    private final List<String> boundStations = new ArrayList<>();
    private String customName = "";
    private float volume = 1.0F;
    /** 停用后不再参与任何播报（类似调音台静音，但状态会持久保存）。 */
    private boolean muted;
    private int playingTicks;
    /** 区块刚加载：等下一个服务端 tick 再检查是否要接上正在进行的播报。 */
    private boolean adoptPending;

    // Transient playback state for synchronization
    private long activeSession = -1;
    private List<String> activeTokens = List.of();
    private String activeTitle = "";
    private String activeStation = "";
    private Map<String, PlayAnnouncementPacket.AudioSource> activeAudioSources = Map.of();
    private long playbackStartTime = -1;
    private long activeExpireMs = -1;
    private float activeVolume = 1.0F;
    /** 当前播报优先级：高优先级可以打断低优先级。 */
    private int activePriority;
    /** 兜底上限：即使客户端没有上报结束，也不会永远显示为播放中。 */
    private static final long ACTIVE_SAFETY_MS = 10 * 60 * 1000L;
    /** 估算时长到达前多久开始续期（提前续期，避免过期瞬间被判为“已结束”）。 */
    private static final long ACTIVE_RENEW_LEAD_MS = 15_000L;
    /** 每次按“仍在收听”续期延长的时间。 */
    private static final long ACTIVE_RENEW_WINDOW_MS = 60_000L;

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

    /** 单个音箱的音量倍率（0.0 ~ 2.0）。 */
    public float getVolume() {
        return volume;
    }

    public void setVolume(float volume) {
        this.volume = Math.max(0.0F, Math.min(2.0F, volume));
        setChanged();
    }

    /** 音箱是否已被停用（停用后所有播报都会跳过它）。 */
    public boolean isMuted() {
        return muted;
    }

    public void setMuted(boolean muted) {
        if (this.muted == muted)
            return;
        this.muted = muted;
        if (muted)
            clearActivePlayback();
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

    /** 是否绑定到「大厅」区域（含分区大厅 大厅@CK-01；大厅只播放进近提示）。 */
    public boolean isHallSpeaker() {
        for (String station : boundStations)
            if (com.trainbroadcast.StationDirectory.isHallRegion(station))
                return true;
        return false;
    }

    // --- 听觉范围 ---

    /** 以音箱为中心的球形可听半径（与 sounds.json 的 attenuation_distance 保持一致）。 */
    public static final double RANGE_RADIUS = 20.0;

    /** 音箱朝向（水平方向）。 */
    public Direction getFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(SpeakerBlock.FACING)
            ? state.getValue(SpeakerBlock.FACING)
            : Direction.NORTH;
    }

    /** 到音箱中心的距离平方，用于挑选最近的音箱。 */
    public double distanceSq(double x, double y, double z) {
        double dx = x - (worldPosition.getX() + 0.5);
        double dy = y - (worldPosition.getY() + 0.5);
        double dz = z - (worldPosition.getZ() + 0.5);
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 是否在该音箱的可听范围内。
     *
     * <p>距离衰减完全交给 Minecraft 声音引擎（与原版唱片机一致的线性衰减），
     * 这里只做球形范围判定，因此玩家在半径内走动时音量是连续变化的，
     * 不会出现方向性的硬边界。
     */
    public float hearingFactor(double x, double y, double z) {
        return distanceSq(x, y, z) <= RANGE_RADIUS * RANGE_RADIUS ? 1.0F : 0.0F;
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
        // 区块可能是在播报开始之后才被加载的（玩家刚走进来），这里按原始进度接上
        if (adoptPending) {
            adoptPending = false;
            DeferredAnnouncements.adopt(this);
        }
        // 客户端没有上报结束时的兜底：到期立即清理，避免“正在播放”索引长期挂着死条目。
        refreshActiveWindow();
        if (playingTicks <= 0)
            return;
        playingTicks--;
        if (playingTicks == 0 && getBlockState().getValue(SpeakerBlock.ENABLED))
            level.setBlock(worldPosition, getBlockState().setValue(SpeakerBlock.ENABLED, false), 3);
    }

    /**
     * 估算时长只是兜底，不是播放截止时间。
     *
     * <p>只要还有客户端在跟播这场播报（长录音、整段 preset、音乐等都比估算长得多），
     * 就在到期前续期；客户端真正播完后会主动上报结束，届时立即清理。
     * 提前续期而不是过期后补救，是为了避免过期的那一瞬被收听检测判定为“已结束”，
     * 从而下发音量 0 把还在播的音频掐断。
     */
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

    /**
     * 记录这次播报的状态，供走进范围的玩家同步以及主机界面展示。
     * 真实时长由客户端上报结束事件来清理，这里只保留一个安全上限。
     */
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
            SpeakerRegistry.markPlaying(this);
        setChanged();
    }

    /**
     * 粗估一场播报的时长，用于在没有客户端上报结束时及时把“正在播放”状态清掉。
     *
     * <p>估计要偏保守：估算过短会在音频还没播完时就把音箱判为结束，
     * 随后下发音量 0 把尾巴掐掉（关门提示等单段音频尤其明显）。
     * 客户端播放结束会主动上报，届时立即清理。
     */
    private static long estimatedDurationMs(List<String> tokens) {
        long estimate = 10_000L + Math.max(1, tokens.size()) * 15_000L;
        return Math.min(estimate, ACTIVE_SAFETY_MS);
    }

    /** 本次播报实际使用的音量（已包含主机总音量与本音箱音量）。 */
    public float getActiveVolume() {
        return activeVolume;
    }

    /** 当前播报的优先级，0 最低。 */
    public int getActivePriority() {
        return activePriority;
    }

    /** 播放中调整音量时刷新当前播报的有效音量。 */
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

    /** 本次播报的类型名（如“进站预告”“晚点信息”）。 */
    public String getActiveTitle() {
        return activeTitle;
    }

    /** 本场播报归属的站点名。 */
    public String getActiveStation() {
        return activeStation;
    }

    public Map<String, PlayAnnouncementPacket.AudioSource> getActiveAudioSources() {
        return activeAudioSources;
    }

    public long getPlaybackStartTime() {
        return playbackStartTime;
    }

    /** 是否正在播放音频（与 LED 指示灯的短时状态相互独立）。 */
    public boolean isPlayingAudio() {
        return activeSession != -1 && System.currentTimeMillis() < activeExpireMs;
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
        // 播放状态是临时的，重载后不应继续"正在播放"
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
