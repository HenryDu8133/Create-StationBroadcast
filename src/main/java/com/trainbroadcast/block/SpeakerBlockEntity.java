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

/**
 * Speaker block entity: stores bound station names, the coverage box and the
 * transient "playing" state that drives the red/green LED model swap.
 */
public class SpeakerBlockEntity extends BlockEntity {

    private final List<String> boundStations = new ArrayList<>();
    private String customName = "";
    private BlockPos minCorner;
    private BlockPos maxCorner;
    private int playingTicks;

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
        boundStations.clear();
        ListTag stations = tag.getList("BoundStations", Tag.TAG_STRING);
        for (int i = 0; i < stations.size(); i++)
            boundStations.add(stations.getString(i));
        if (tag.contains("MinCorner"))
            minCorner = NbtUtils.readBlockPos(tag, "MinCorner").orElse(worldPosition.offset(-8, -8, -8));
        if (tag.contains("MaxCorner"))
            maxCorner = NbtUtils.readBlockPos(tag, "MaxCorner").orElse(worldPosition.offset(8, 8, 8));
        playingTicks = tag.getInt("PlayingTicks");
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
