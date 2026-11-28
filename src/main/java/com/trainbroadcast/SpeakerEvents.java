package com.trainbroadcast;

import com.trainbroadcast.item.SpeakerItem;
import com.trainbroadcast.network.AnnouncementVolumePacket;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
 * Server-side listening logic: works out which speaker a player is currently
 * hearing (a rectangle 20 blocks to each side and 10 blocks in front of the
 * speaker) and keeps the effective volume in sync so walking away fades out.
 *
 * <p>Also routes the speaker item's right-click interactions.
 */
public class SpeakerEvents {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** 切换音箱的迟滞距离平方（3 格），避免在两只音箱覆盖区交界处来回抖动。 */
    private static final double SWITCH_HYSTERESIS_SQ = 9.0;

    /** 记录玩家当前听的是哪场播报、通过哪个音箱收听，以及上次下发的音量。 */
    private static final class Listening {
        final long session;
        final BlockPos speakerPos;
        float lastVolume;

        Listening(long session, BlockPos speakerPos, float lastVolume) {
            this.session = session;
            this.speakerPos = speakerPos;
            this.lastVolume = lastVolume;
        }
    }

    private static final Map<UUID, Listening> PLAYER_SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();
    /** 已经下发过“静音”的播报 id，避免每 5 tick 重复发包。 */
    private static final Map<UUID, Long> MUTED_SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    /** 播放中调整音量时，把主机音量同步给正在收听这场播报的玩家（距离衰减由声音引擎负责）。 */
    public static void pushVolume(SpeakerBlockEntity speaker, float activeVolume) {
        if (!(speaker.getLevel() instanceof ServerLevel level))
            return;
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            if (player.level() != level)
                continue;
            Listening listening = PLAYER_SESSIONS.get(player.getUUID());
            boolean inRange = speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) > 0.0F;
            boolean sameSpot = listening != null && listening.session == speaker.getActiveSession()
                && listening.speakerPos.equals(speaker.getBlockPos());
            if (inRange || sameSpot) {
                if (sameSpot)
                    listening.lastVolume = activeVolume;
                PacketDistributor.sendToPlayer(player,
                    new AnnouncementVolumePacket(speaker.getActiveSession(), activeVolume));
            }
        }
    }

    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PLAYER_SESSIONS.remove(event.getEntity().getUUID());
        MUTED_SESSIONS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player))
            return;
        if (player.level().isClientSide)
            return;
        // 每 5 tick（0.25 秒）刷新一次，让走动时的音量衰减更顺滑
        if (player.tickCount % 5 != 0)
            return;

        Listening listening = PLAYER_SESSIONS.get(player.getUUID());

        SpeakerBlockEntity best = null;
        double bestDistance = Double.MAX_VALUE;
        long bestSession = Long.MIN_VALUE;
        int bestPriority = -1;
        // 正在收听的这场播报（仍在范围内时优先保持，避免被同优先级的其它播报顶掉）
        SpeakerBlockEntity current = null;
        int currentPriority = -1;
        // 只扫描“正在播放”的音箱，不再把所有已加载音箱都遍历一遍
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getPlaying(player.serverLevel())) {
            if (speaker.isMuted())
                continue;
            if (speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) <= 0.0F)
                continue;
            double distance = speaker.distanceSq(player.getX(), player.getY(), player.getZ());
            long session = speaker.getActiveSession();
            int priority = speaker.getActivePriority();
            if (listening != null && session == listening.session) {
                current = speaker;
                currentPriority = priority;
            }
            // 优先收听优先级最高的播报；同级时优先“最新开始”的播报，避免旧播报把新播报顶掉。
            boolean better = best == null
                || priority > bestPriority
                || (priority == bestPriority
                    && (session > bestSession
                        || (session == bestSession && distance < bestDistance)));
            if (better) {
                best = speaker;
                bestDistance = distance;
                bestSession = session;
                bestPriority = priority;
            }
        }
        // 已经在收听某场播报时，同优先级下优先保持“当前音箱”，避免在覆盖区边缘来回跳；
        // 但玩家明显走到另一只音箱附近时应该切过去（3 格迟滞），
        // 否则两只音箱覆盖区重叠时会一直停留在最初那只音箱上。
        if (current != null) {
            double currentDist = current.distanceSq(player.getX(), player.getY(), player.getZ());
            if (best == null) {
                best = current;
                bestDistance = currentDist;
            } else if (best != current) {
                if (best.getActivePriority() < currentPriority) {
                    best = current;
                    bestDistance = currentDist;
                } else if (best.getActivePriority() == currentPriority
                        && currentDist <= bestDistance + SWITCH_HYSTERESIS_SQ) {
                    best = current;
                    bestDistance = currentDist;
                }
            }
        }

        if (best != null) {
            long session = best.getActiveSession();
            // 音量只取主机/音箱设定值，距离衰减交给声音引擎（唱片机式线性衰减）
            float volume = best.getActiveVolume();
            boolean sameSpot = listening != null && listening.session == session
                && listening.speakerPos.equals(best.getBlockPos());
            if (!sameSpot) {
                // 进入了一个新的音箱范围：从当前进度接上
                BlockPos pos = best.getBlockPos();
                PLAYER_SESSIONS.put(player.getUUID(), new Listening(session, pos, volume));
                float elapsedSeconds =
                    (System.currentTimeMillis() - best.getPlaybackStartTime()) / 1000.0f;
                PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                    session, best.getActiveTokens(), best.getActiveTitle(), best.getActiveStation(), volume,
                    TrainBroadcastConfig.PITCH.get().floatValue(), best.getActivePriority(),
                    true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsedSeconds,
                    best.getActiveAudioSources()));
            } else if (Float.compare(listening.lastVolume, volume) != 0) {
                // 同一音箱：只有音量真的变化时才发包，避免每个玩家每 0.25 秒一个无效音量包
                listening.lastVolume = volume;
                PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, volume));
            }
            MUTED_SESSIONS.remove(player.getUUID());
        } else if (listening != null) {
            SpeakerBlockEntity listened = player.level().getBlockEntity(listening.speakerPos)
                instanceof SpeakerBlockEntity speaker ? speaker : null;
            boolean inRange = listened != null && !listened.isMuted()
                && listened.hearingFactor(player.getX(), player.getY(), player.getZ()) > 0.0F;
            boolean alreadyMuted = Long.valueOf(listening.session)
                .equals(MUTED_SESSIONS.get(player.getUUID()));
            if (inRange) {
                // 服务端可能已清理播放状态，但玩家仍站在音箱范围内：
                // 此时不能把本机还在播的音频静音，否则会“播到一半突然没声音”。
                if (alreadyMuted) {
                    MUTED_SESSIONS.remove(player.getUUID());
                    PacketDistributor.sendToPlayer(player,
                        new AnnouncementVolumePacket(listening.session, listened.getActiveVolume()));
                }
            } else if (!alreadyMuted) {
                // 真正走出所有听觉范围：本机继续按原进度静音播放，重新进入范围时直接恢复音量，
                // 因此既不会“离开后还在响”，也不会“回来后又从头播”或彻底听不到。
                LOGGER.info("TrainBroadcast 玩家 {} 离开收听范围，静音播报 session={}",
                    player.getGameProfile().getName(), listening.session);
                MUTED_SESSIONS.put(player.getUUID(), listening.session);
                PacketDistributor.sendToPlayer(player,
                    new AnnouncementVolumePacket(listening.session, 0.0F));
            }
        }
    }

    /** 客户端报告某场播报播放完毕：解除该玩家的收听/静音标记，便于接上其它仍在播放的播报。 */
    public static void onSessionFinished(UUID playerId, long session) {
        Listening listening = PLAYER_SESSIONS.get(playerId);
        if (listening != null && listening.session == session)
            PLAYER_SESSIONS.remove(playerId);
        MUTED_SESSIONS.remove(playerId);
    }

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Player player = event.getEntity();
        ItemStack stack = event.getItemStack();
        if (!(stack.getItem() instanceof SpeakerItem))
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
