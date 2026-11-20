package com.trainbroadcast.item;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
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
 * The broadcast speaker item. Stores the pending binding list in the item's
 * {@code custom_data} component; the actual block right-click interactions are
 * routed through {@code SpeakerEvents}.
 */
public class SpeakerItem extends BlockItem {

    private static final String KEY_STATIONS = "BoundStations";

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
        return InteractionResultHolder.pass(stack);
    }
}
