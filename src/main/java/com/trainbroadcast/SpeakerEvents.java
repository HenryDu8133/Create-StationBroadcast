package com.trainbroadcast;

import com.trainbroadcast.item.SpeakerItem;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Map;
import java.util.UUID;

import com.trainbroadcast.network.PlayAnnouncementPacket;
import com.trainbroadcast.block.SpeakerBlockEntity;

/**
 * Routes the speaker item's block right-click interactions before block
 * placement / block use happens: bind to a train station, enter coverage-area
 * selection on shift+right-click of a speaker, and clear bindings otherwise.
 */
public class SpeakerEvents {

    /** 与 sounds.json 中 announcement 的 attenuation_distance 保持一致。 */
    private static final double HEAR_RANGE_SQR = 48.0 * 48.0;

    // 记录玩家当前正在听哪场播报（session）以及通过哪个音箱收听
    private record Listening(long session, BlockPos speakerPos) {}

    private static final Map<UUID, Listening> PLAYER_SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    /** 播放中音量变化时，推送给正在通过该音箱收听这场播报的玩家。 */
    public static void pushVolume(net.minecraft.server.level.ServerLevel level, long session,
                                  BlockPos speakerPos, float volume) {
        for (net.minecraft.server.level.ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            if (player.level() != level)
                continue;
            Listening listening = PLAYER_SESSIONS.get(player.getUUID());
            boolean hears = listening != null && listening.session() == session
                && listening.speakerPos().equals(speakerPos);
            if (!hears) {
                // 记录还没建立时（刚开始播放的半秒内）按声源距离兜底
                double distance = player.distanceToSqr(
                    speakerPos.getX() + 0.5, speakerPos.getY() + 0.5, speakerPos.getZ() + 0.5);
                hears = distance <= HEAR_RANGE_SQR;
            }
            if (hears)
                PacketDistributor.sendToPlayer(player,
                    new com.trainbroadcast.network.AnnouncementVolumePacket(session, volume));
        }
    }

    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PLAYER_SESSIONS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity().level().isClientSide)
            return;
        
        // 每 10 tick 检查一次 (半秒) 更加及时
        if (event.getEntity().tickCount % 10 != 0)
            return;

        net.minecraft.server.level.ServerPlayer player = (net.minecraft.server.level.ServerPlayer) event.getEntity();
        Listening listening = PLAYER_SESSIONS.get(player.getUUID());
        Long currentSession = listening == null ? null : listening.session();

        SpeakerBlockEntity playingSpeaker = null;
        
        // 找出玩家听觉范围内（声源衰减半径）正在播放的音箱
        double nearestDistance = Double.MAX_VALUE;
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getAllLoaded(player.serverLevel())) {
            if (!speaker.isPlayingAudio())
                continue;
            double distance = player.distanceToSqr(
                speaker.getBlockPos().getX() + 0.5,
                speaker.getBlockPos().getY() + 0.5,
                speaker.getBlockPos().getZ() + 0.5);
            if (distance <= HEAR_RANGE_SQR && distance < nearestDistance) {
                playingSpeaker = speaker;
                nearestDistance = distance;
            }
        }

        if (playingSpeaker != null) {
            long session = playingSpeaker.getActiveSession();
            if (currentSession == null || currentSession != session) {
                // 玩家进入了声源范围，发送同步包（从当前进度接上）
                BlockPos pos = playingSpeaker.getBlockPos();
                PLAYER_SESSIONS.put(player.getUUID(), new Listening(session, pos));

                float elapsedSeconds = (System.currentTimeMillis() - playingSpeaker.getPlaybackStartTime()) / 1000.0f;
                
                PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                    session, playingSpeaker.getActiveTokens(),
                    playingSpeaker.getActiveVolume(),
                    TrainBroadcastConfig.PITCH.get().floatValue(),
                    true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsedSeconds,
                    playingSpeaker.getActiveAudioSources()));
            }
        } else if (currentSession != null) {
            // 离开声源范围：声音由声源衰减自然变弱，这里只清除记录，便于再次进入时重新同步
            PLAYER_SESSIONS.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Player player = event.getEntity();
        ItemStack stack = event.getItemStack();
        if (stack.getItem() != ModBlocks.SPEAKER_ITEM.get())
            return;

        Level level = event.getLevel();
        boolean server = !level.isClientSide;

        if (player.isShiftKeyDown()) {
            // Shift+right-click: clear bindings.
            if (server) {
                SpeakerItem.clearBindings(stack);
                player.displayClientMessage(Component.literal("已清除音箱绑定"), true);
            }
            event.setCanceled(true);
            return;
        }
        // Otherwise: fall through to normal block placement.
    }
}
