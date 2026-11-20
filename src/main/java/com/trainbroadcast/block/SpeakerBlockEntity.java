package com.trainbroadcast.block;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcastConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.trainbroadcast.network.PlayAnnouncementPacket;

/**
 * Speaker block entity: stores bound station names, the coverage box and the
 * transient "playing" state that drives the red/green LED model swap.
 */
public class SpeakerBlockEntity extends BlockEntity {

    private final List<String> boundStations = new ArrayList<>();
    private String customName = "";
    private float volume = 1.0F;
    private BlockPos minCorner;
    private BlockPos maxCorner;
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
        super(ModBlocks.SPEAKER_BE.get(), pos, state);
        minCorner = pos.offset(-8, -8, -8);
        maxCorner = pos.offset(8, 8, 8);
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

    // --- coverage ---

    public BlockPos getMinCorner() {
        return minCorner;
    }

    public BlockPos getMaxCorner() {
        return maxCorner;
    }

    public void setCoverage(BlockPos corner1, BlockPos corner2) {
        int maxDim = TrainBroadcastConfig.COVERAGE_MAX_SIZE.get();
        int minX = Math.min(corner1.getX(), corner2.getX());
        int minY = Math.min(corner1.getY(), corner2.getY());
        int minZ = Math.min(corner1.getZ(), corner2.getZ());
        int maxX = Math.min(Math.max(corner1.getX(), corner2.getX()), minX + maxDim - 1);
        int maxY = Math.min(Math.max(corner1.getY(), corner2.getY()), minY + maxDim - 1);
        int maxZ = Math.min(Math.max(corner1.getZ(), corner2.getZ()), minZ + maxDim - 1);
        minCorner = new BlockPos(minX, minY, minZ);
        maxCorner = new BlockPos(maxX, maxY, maxZ);
        setChanged();
    }

    public boolean contains(BlockPos pos) {
        return pos.getX() >= minCorner.getX() && pos.getX() <= maxCorner.getX()
            && pos.getY() >= minCorner.getY() && pos.getY() <= maxCorner.getY()
            && pos.getZ() >= minCorner.getZ() && pos.getZ() <= maxCorner.getZ();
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
        tag.put("MinCorner", NbtUtils.writeBlockPos(minCorner));
        tag.put("MaxCorner", NbtUtils.writeBlockPos(maxCorner));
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
        if (tag.contains("MinCorner"))
            minCorner = NbtUtils.readBlockPos(tag, "MinCorner").orElse(worldPosition.offset(-8, -8, -8));
        if (tag.contains("MaxCorner"))
            maxCorner = NbtUtils.readBlockPos(tag, "MaxCorner").orElse(worldPosition.offset(8, 8, 8));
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
