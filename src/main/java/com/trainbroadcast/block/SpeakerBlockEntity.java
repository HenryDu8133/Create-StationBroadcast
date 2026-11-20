package com.trainbroadcast.block;

import com.trainbroadcast.ModBlocks;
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
    private int playingTicks;

    // Transient playback state for synchronization
    private long activeSession = -1;
    private List<String> activeTokens = List.of();
    private Map<String, PlayAnnouncementPacket.AudioSource> activeAudioSources = Map.of();
    private long playbackStartTime = -1;
    private long activeExpireMs = -1;
    private float activeVolume = 1.0F;
    /** 兜底上限：即使客户端没有上报结束，也不会永远显示为播放中。 */
    private static final long ACTIVE_SAFETY_MS = 10 * 60 * 1000L;

    public SpeakerBlockEntity(BlockPos pos, BlockState state) {
        this(resolveType(state), pos, state);
    }

    public SpeakerBlockEntity(net.minecraft.world.level.block.entity.BlockEntityType<?> type,
                              BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    /** 壁挂与吸顶音箱共用同一套逻辑，但方块实体类型不同。 */
    private static net.minecraft.world.level.block.entity.BlockEntityType<?> resolveType(BlockState state) {
        return state.getBlock() instanceof CeilingSpeakerBlock
            ? ModBlocks.CEILING_SPEAKER_BE.get()
            : ModBlocks.SPEAKER_BE.get();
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

    // --- 听觉范围 ---

    /** 以音箱为中心的左右覆盖，各 20 格。 */
    public static final double RANGE_SIDE = 20.0;
    /** 音箱正前方的覆盖深度。 */
    public static final double RANGE_FORWARD = 10.0;

    /** 音箱朝向（水平方向）。 */
    public Direction getFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(SpeakerBlock.FACING)
            ? state.getValue(SpeakerBlock.FACING)
            : Direction.NORTH;
    }

    /**
     * 听觉权重：0 表示在范围外，1 表示紧邻音箱正面满音量。
     *
     * <p>范围是以音箱为中心、左右各 {@link #RANGE_SIDE} 格、正前方
     * {@link #RANGE_FORWARD} 格的矩形。距离音箱越远权重越低，到矩形边界正好降为 0，
     * 因此玩家走远时音量会连续衰减，而不是只在边缘突然变小。
     */
    public float hearingFactor(double x, double y, double z) {
        Direction facing = getFacing();
        Direction right = facing.getClockWise();
        double dx = x - (worldPosition.getX() + 0.5);
        double dz = z - (worldPosition.getZ() + 0.5);
        double forward = dx * facing.getStepX() + dz * facing.getStepZ();
        double lateral = dx * right.getStepX() + dz * right.getStepZ();
        if (forward < 0.0 || forward > RANGE_FORWARD || Math.abs(lateral) > RANGE_SIDE)
            return 0.0F;

        // 归一化到矩形边界：0 = 音箱位置，1 = 左右/前后边界
        double fx = Math.abs(lateral) / RANGE_SIDE;
        double fz = forward / RANGE_FORWARD;
        double edge = Math.max(fx, fz);

        // 紧邻音箱的一小圈保持满音量，之后线性衰减，到边界为 0
        final double fullVolumeZone = 0.2;
        double fade = edge <= fullVolumeZone
            ? 1.0
            : 1.0 - (edge - fullVolumeZone) / (1.0 - fullVolumeZone);
        return (float) Math.max(0.0, Math.min(1.0, fade));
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
        if (playingTicks <= 0 || level == null)
            return;
        playingTicks--;
        if (playingTicks == 0 && getBlockState().getValue(SpeakerBlock.ENABLED))
            level.setBlock(worldPosition, getBlockState().setValue(SpeakerBlock.ENABLED, false), 3);
    }

    /**
     * 记录这次播报的状态，供走进范围的玩家同步以及主机界面展示。
     * 真实时长由客户端上报结束事件来清理，这里只保留一个安全上限。
     */
    public void setActivePlayback(long session, List<String> tokens,
                                  Map<String, PlayAnnouncementPacket.AudioSource> audioSources, long startTime) {
        this.activeSession = session;
        this.activeTokens = List.copyOf(tokens);
        this.activeAudioSources = Map.copyOf(audioSources);
        this.playbackStartTime = startTime;
        this.activeExpireMs = startTime + ACTIVE_SAFETY_MS;
        setChanged();
    }

    public void setActivePlayback(long session, List<String> tokens,
                                  Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                                  long startTime, float volume) {
        this.activeVolume = volume;
        setActivePlayback(session, tokens, audioSources, startTime);
    }

    /** 本次播报实际使用的音量（已包含主机总音量与本音箱音量）。 */
    public float getActiveVolume() {
        return activeVolume;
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
        this.activeAudioSources = Map.of();
        this.playbackStartTime = -1;
        this.activeExpireMs = -1;
        setChanged();
    }

    public long getActiveSession() {
        return activeSession;
    }

    public List<String> getActiveTokens() {
        return activeTokens;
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
        if (level != null && !level.isClientSide)
            SpeakerRegistry.register(this);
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
        boundStations.clear();
        ListTag stations = tag.getList("BoundStations", Tag.TAG_STRING);
        for (int i = 0; i < stations.size(); i++)
            boundStations.add(stations.getString(i));
        playingTicks = tag.getInt("PlayingTicks");
        // 播放状态是临时的，重载后不应继续"正在播放"
        activeSession = -1;
        activeTokens = List.of();
        activeAudioSources = Map.of();
        playbackStartTime = -1;
        activeExpireMs = -1;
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
