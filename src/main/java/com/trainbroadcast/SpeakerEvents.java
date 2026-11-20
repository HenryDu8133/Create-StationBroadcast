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
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.trainbroadcast.network.PlayAnnouncementPacket;
import com.trainbroadcast.network.StopAnnouncementPacket;
import com.trainbroadcast.block.SpeakerBlockEntity;

/**
 * Routes the speaker item's block right-click interactions before block
 * placement / block use happens: bind to a train station, enter coverage-area
 * selection on shift+right-click of a speaker, and clear bindings otherwise.
 */
public class SpeakerEvents {

    // 记录玩家当前正在听的 session
    private final Map<UUID, Long> playerCurrentSession = new HashMap<>();

    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        playerCurrentSession.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity().level().isClientSide)
            return;
        
        // 每 10 tick 检查一次 (半秒) 更加及时
        if (event.getEntity().tickCount % 10 != 0)
            return;

        net.minecraft.server.level.ServerPlayer player = (net.minecraft.server.level.ServerPlayer) event.getEntity();
        Long currentSession = playerCurrentSession.get(player.getUUID());

        SpeakerBlockEntity playingSpeaker = null;
        
        // 查找玩家当前所在的正在播放的音箱区域
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getAllLoaded(player.serverLevel())) {
            if (speaker.isPlayingAudio() && speaker.contains(player.blockPosition())) {
                playingSpeaker = speaker;
                break;
            }
        }

        if (playingSpeaker != null) {
            long session = playingSpeaker.getActiveSession();
            if (currentSession == null || currentSession != session) {
                // 玩家进入了一个正在播放的音箱区域，发送同步包
                playerCurrentSession.put(player.getUUID(), session);
                
                float elapsedSeconds = (System.currentTimeMillis() - playingSpeaker.getPlaybackStartTime()) / 1000.0f;
                BlockPos pos = playingSpeaker.getBlockPos();
                
                PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                    session, playingSpeaker.getActiveTokens(),
                    TrainBroadcastConfig.VOLUME.get().floatValue(),
                    TrainBroadcastConfig.PITCH.get().floatValue(),
                    true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsedSeconds,
                    playingSpeaker.getActiveAudioSources(),
                    playingSpeaker.getMinCorner(), playingSpeaker.getMaxCorner()));
            }
        } else {
            // 玩家不在任何正在播放的音箱区域内
            if (currentSession != null) {
                // 离开区域或播放结束，停止客户端的声音
                playerCurrentSession.remove(player.getUUID());
                PacketDistributor.sendToPlayer(player, new StopAnnouncementPacket());
            }
        }
    }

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
