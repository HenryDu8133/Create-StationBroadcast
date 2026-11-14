package com.trainbroadcast.item;

import com.trainbroadcast.block.SpeakerBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The broadcast speaker item. Stores the pending binding list and the
 * coverage-area selection state in the item's {@code custom_data} component;
 * the actual block right-click interactions are routed through
 * {@code SpeakerEvents}.
 */
public class SpeakerItem extends BlockItem {

    private static final String KEY_STATIONS = "BoundStations";
    private static final String KEY_SELECTING = "SelectingArea";
    private static final String KEY_SPEAKER = "AreaSpeaker";
    private static final String KEY_CORNER1 = "AreaCorner1";

    public SpeakerItem(Block block, Properties properties) {
        super(block, properties);
    }

    private static CompoundTag custom(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    private static void mutate(ItemStack stack, Consumer<CompoundTag> action) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, action);
    }

    // --- bindings ---

    public static List<String> getBoundStations(ItemStack stack) {
        List<String> list = new ArrayList<>();
        ListTag lt = custom(stack).getList(KEY_STATIONS, Tag.TAG_STRING);
        for (int i = 0; i < lt.size(); i++)
            list.add(lt.getString(i));
        return list;
    }

    public static boolean bindStation(ItemStack stack, String stationName) {
        boolean[] added = {false};
        mutate(stack, tag -> {
            ListTag lt = tag.getList(KEY_STATIONS, Tag.TAG_STRING);
            for (int i = 0; i < lt.size(); i++)
                if (lt.getString(i).equals(stationName))
                    return;
            lt.add(StringTag.valueOf(stationName));
            tag.put(KEY_STATIONS, lt);
            added[0] = true;
        });
        return added[0];
    }

    public static void clearBindings(ItemStack stack) {
        mutate(stack, tag -> tag.remove(KEY_STATIONS));
    }

    // --- coverage selection ---

    public static boolean isSelectingArea(ItemStack stack) {
        return custom(stack).getBoolean(KEY_SELECTING);
    }

    public static void startAreaSelection(ItemStack stack, BlockPos speakerPos) {
        mutate(stack, tag -> {
            tag.putBoolean(KEY_SELECTING, true);
            tag.put(KEY_SPEAKER, NbtUtils.writeBlockPos(speakerPos));
            tag.remove(KEY_CORNER1);
        });
    }

    public static void cancelAreaSelection(ItemStack stack) {
        mutate(stack, tag -> {
            tag.remove(KEY_SELECTING);
            tag.remove(KEY_SPEAKER);
            tag.remove(KEY_CORNER1);
        });
    }

    /**
     * Handles a block click while selecting the coverage area.
     *
     * @return 0 = not selecting, 1 = first corner just recorded, 2 = completed.
     */
    public static int handleAreaCorner(ItemStack stack, Level level, BlockPos clicked) {
        CompoundTag tag = custom(stack);
        if (!tag.getBoolean(KEY_SELECTING))
            return 0;
        BlockPos speakerPos = NbtUtils.readBlockPos(tag, KEY_SPEAKER).orElse(null);
        if (speakerPos == null) {
            cancelAreaSelection(stack);
            return 0;
        }
        if (!tag.contains(KEY_CORNER1)) {
            mutate(stack, t -> t.put(KEY_CORNER1, NbtUtils.writeBlockPos(clicked)));
            return 1;
        }
        BlockPos corner1 = NbtUtils.readBlockPos(tag, KEY_CORNER1).orElse(clicked);
        cancelAreaSelection(stack);
        if (level.getBlockEntity(speakerPos) instanceof SpeakerBlockEntity be)
            be.setCoverage(corner1, clicked);
        return 2;
    }

    // --- air right-click ---

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide) {
                clearBindings(stack);
                player.displayClientMessage(Component.literal("已清除音箱绑定"), true);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        if (isSelectingArea(stack)) {
            if (!level.isClientSide) {
                cancelAreaSelection(stack);
                player.displayClientMessage(Component.literal("已取消覆盖区域设置"), true);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        return InteractionResultHolder.pass(stack);
    }
}
