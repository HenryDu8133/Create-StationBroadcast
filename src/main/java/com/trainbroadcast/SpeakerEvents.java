package com.trainbroadcast;

import com.simibubi.create.content.trains.station.GlobalStation;
import com.simibubi.create.content.trains.station.StationBlockEntity;
import com.trainbroadcast.item.SpeakerItem;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Routes the speaker item's block right-click interactions before block
 * placement / block use happens: bind to a train station, enter coverage-area
 * selection on shift+right-click of a speaker, and clear bindings otherwise.
 */
public class SpeakerEvents {

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Player player = event.getEntity();
        ItemStack stack = event.getItemStack();
        if (stack.getItem() != ModBlocks.SPEAKER_ITEM.get())
            return;

        Level level = event.getLevel();
        BlockPos pos = event.getPos();
        BlockState state = level.getBlockState(pos);
        boolean server = !level.isClientSide;

        // Coverage selection in progress: any block click sets a corner.
        if (SpeakerItem.isSelectingArea(stack)) {
            if (server) {
                int r = SpeakerItem.handleAreaCorner(stack, level, pos);
                if (r == 1)
                    player.displayClientMessage(Component.literal("已设置角点1，请右键对角点2"), true);
                else if (r == 2)
                    player.displayClientMessage(Component.literal("覆盖区域已设置"), true);
            }
            event.setCanceled(true);
            return;
        }

        if (player.isShiftKeyDown()) {
            // Shift+right-click a speaker: enter coverage-area selection.
            if (state.is(ModBlocks.SPEAKER.get())) {
                if (server) {
                    SpeakerItem.startAreaSelection(stack, pos);
                    player.displayClientMessage(Component.literal("进入覆盖区域设置：右键设置两个对角点，shift+右键空气取消"), true);
                }
                event.setCanceled(true);
                return;
            }
            // Shift+right-click anything else: clear bindings.
            if (server) {
                SpeakerItem.clearBindings(stack);
                player.displayClientMessage(Component.literal("已清除音箱绑定"), true);
            }
            event.setCanceled(true);
            return;
        }

        // Right-click a train station: bind it. (暂时禁用，等待 VirtualBlockEntity 适配)
        BlockEntity be = level.getBlockEntity(pos);
        /*
        if (be instanceof StationBlockEntity stationBE) {
            GlobalStation gs = stationBE.getStation();
            if (gs != null) {
                if (server) {
                    boolean added = SpeakerItem.bindStation(stack, gs.name);
                    player.displayClientMessage(Component.literal(added
                        ? "已绑定站点：" + gs.name
                        : "该站点已绑定过"), true);
                }
                event.setCanceled(true);
            }
        }
        */
        // Otherwise: fall through to normal block placement.
    }
}
