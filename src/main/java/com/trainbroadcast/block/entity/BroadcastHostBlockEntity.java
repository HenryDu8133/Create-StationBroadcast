package com.trainbroadcast.block.entity;

import com.trainbroadcast.ModBlocks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public class BroadcastHostBlockEntity extends BlockEntity {

    private String stationId = "";
    private String chineseName = "";
    private java.util.List<String> selectedStations = new java.util.ArrayList<>();
    private String selectedPresetToken = "";
    private float masterVolume = 1.0F;

    public BroadcastHostBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.BROADCAST_HOST_BE.get(), pos, state);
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

    public void setMasterVolume(float masterVolume) {
        this.masterVolume = Math.max(0.0F, Math.min(2.0F, masterVolume));
        setChanged();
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
