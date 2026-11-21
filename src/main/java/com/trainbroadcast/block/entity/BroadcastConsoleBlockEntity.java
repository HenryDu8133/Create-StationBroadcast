package com.trainbroadcast.block.entity;

import com.trainbroadcast.ModBlocks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 广播控制台方块实体：只保存本机的站点绑定信息。
 *
 * <p>扬声器绑定、音量和预设音频都从同编号的广播主机配置（host_profiles.json）读取，
 * 控制台本身不修改主机配置。
 */
public class BroadcastConsoleBlockEntity extends BlockEntity {

    private String stationId = "";
    private String chineseName = "";

    public BroadcastConsoleBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.BROADCAST_CONSOLE_BE.get(), pos, state);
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

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide)
            com.trainbroadcast.BroadcastConsoleRegistry.register(this);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        com.trainbroadcast.BroadcastConsoleRegistry.unregister(this);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("StationId", this.stationId);
        tag.putString("ChineseName", this.chineseName);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.stationId = tag.getString("StationId");
        this.chineseName = tag.getString("ChineseName");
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
