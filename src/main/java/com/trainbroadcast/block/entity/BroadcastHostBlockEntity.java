package com.trainbroadcast.block.entity;

import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.StationAudioMapping;
import com.trainbroadcast.block.BroadcastHostBlock;
import com.trainbroadcast.block.SpeakerBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public class BroadcastHostBlockEntity extends BlockEntity {

    private String stationId = "";
    private String chineseName = "";
    private java.util.List<String> selectedStations = new java.util.ArrayList<>();
    private String selectedPresetToken = "";
    private float masterVolume = 1.0F;
    private final java.util.Map<String, String> stationTokens = new java.util.LinkedHashMap<>();
    private int activeCheckTicks;

    public BroadcastHostBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.BROADCAST_HOST_BE.get(), pos, state);
    }

    /** 每 10 tick 检查一次是否有任意音箱在播放，并把结果写入 ACTIVE 方块状态。 */
    public void serverTick() {
        if (!(this.level instanceof ServerLevel level))
            return;
        if (++this.activeCheckTicks < 10)
            return;
        this.activeCheckTicks = 0;

        // 只跟随本主机管理范围内的音箱，避免别站播报时所有主机一起变亮。
        String filter = this.stationId == null ? "" : this.stationId.trim().toLowerCase(java.util.Locale.ROOT);
        boolean playing = false;
        if (!filter.isEmpty()) {
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getAllLoaded(level)) {
                if (!speaker.isPlayingAudio())
                    continue;
                boolean owns = speaker.getBoundStations().stream()
                    .anyMatch(station -> station != null
                        && station.toLowerCase(java.util.Locale.ROOT).contains(filter));
                if (owns) {
                    playing = true;
                    break;
                }
            }
        }
        BlockState state = getBlockState();
        if (state.hasProperty(BroadcastHostBlock.ACTIVE)
                && state.getValue(BroadcastHostBlock.ACTIVE) != playing)
            level.setBlock(this.worldPosition, state.setValue(BroadcastHostBlock.ACTIVE, playing), 3);
    }

    public String getStationId() {
        return stationId;
    }

    public void setStationId(String stationId) {
        this.stationId = stationId == null ? "" : stationId;
        setChanged();
    }

    public String getChineseName() {
        return chineseName;
    }

    public void setChineseName(String chineseName) {
        this.chineseName = chineseName == null ? "" : chineseName;
        setChanged();
    }

    public java.util.List<String> getSelectedStations() {
        return java.util.List.copyOf(selectedStations);
    }

    public void setSelectedStations(java.util.List<String> selectedStations) {
        this.selectedStations = selectedStations == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(selectedStations);
        setChanged();
    }

    public String getSelectedPresetToken() {
        return selectedPresetToken;
    }

    public void setSelectedPresetToken(String selectedPresetToken) {
        this.selectedPresetToken = selectedPresetToken == null ? "" : selectedPresetToken;
        setChanged();
    }

    /** 广播主机总音量倍率（0.0 ~ 2.0）。 */
    public float getMasterVolume() {
        return masterVolume;
    }

    /** 站点 -> 音频 token 的映射（用于自动播报）。 */
    public java.util.Map<String, String> getStationTokens() {
        return java.util.Map.copyOf(stationTokens);
    }

    public void setStationToken(String station, String token) {
        if (station == null || station.isBlank())
            return;
        if (token == null || token.isBlank())
            stationTokens.remove(station);
        else
            stationTokens.put(station, token);
        StationAudioMapping.put(station, token == null ? "" : token);
        setChanged();
    }

    public void setMasterVolume(float masterVolume) {
        this.masterVolume = Math.max(0.0F, Math.min(2.0F, masterVolume));
        setChanged();
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide)
            com.trainbroadcast.BroadcastHostRegistry.register(this);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        com.trainbroadcast.BroadcastHostRegistry.unregister(this);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("StationId", this.stationId);
        tag.putString("ChineseName", this.chineseName);
        
        net.minecraft.nbt.ListTag stationsList = new net.minecraft.nbt.ListTag();
        for (String s : this.selectedStations) {
            stationsList.add(net.minecraft.nbt.StringTag.valueOf(s));
        }
        tag.put("SelectedStations", stationsList);
        tag.putString("SelectedPresetToken", this.selectedPresetToken);
        tag.putFloat("MasterVolume", this.masterVolume);
        CompoundTag tokens = new CompoundTag();
        this.stationTokens.forEach(tokens::putString);
        tag.put("StationTokens", tokens);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.stationId = tag.getString("StationId");
        this.chineseName = tag.getString("ChineseName");
        
        this.selectedStations.clear();
        if (tag.contains("SelectedStations", 9)) {
            net.minecraft.nbt.ListTag stationsList = tag.getList("SelectedStations", 8);
            for (int i = 0; i < stationsList.size(); i++) {
                this.selectedStations.add(stationsList.getString(i));
            }
        }
        this.selectedPresetToken = tag.getString("SelectedPresetToken");
        this.masterVolume = tag.contains("MasterVolume") ? tag.getFloat("MasterVolume") : 1.0F;
        this.stationTokens.clear();
        CompoundTag tokens = tag.getCompound("StationTokens");
        for (String station : tokens.getAllKeys()) {
            String token = tokens.getString(station);
            if (!token.isEmpty()) {
                this.stationTokens.put(station, token);
                StationAudioMapping.put(station, token);
            }
        }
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
