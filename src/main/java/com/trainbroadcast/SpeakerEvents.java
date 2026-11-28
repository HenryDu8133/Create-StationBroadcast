package com.trainbroadcast;

import com.trainbroadcast.item.SpeakerItem;
import com.trainbroadcast.network.AnnouncementStopPacket;
import com.trainbroadcast.network.AnnouncementVolumePacket;
import com.trainbroadcast.network.PlayAnnouncementPacket;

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

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.trainbroadcast.block.SpeakerBlockEntity;

/**
 * 服务端收听逻辑（每位听众每场播报只跟一只音箱）。
 *
 * <p>同一场播报对所有听众是同步的，但每位听众只需要一条音频流：始终跟着离自己
 * 最近、且在可听范围内的那只音箱。换音箱时客户端只是把声源移过去，不重新开始播放，
 * 因此不会重播、也不会在重叠区域听到两份错位的声音。
 *
 * <p>另外负责音箱物品的右键交互。
 */
public class SpeakerEvents {

    /** 玩家正在收听的某场播报：当前跟着的音箱 + 上次下发的音量。 */
    private static final class Listening {
        final long session;
        BlockPos pos;
        float lastVolume;

        Listening(long session, BlockPos pos, float lastVolume) {
            this.session = session;
            this.pos = pos;
            this.lastVolume = lastVolume;
        }
    }

    /** 换音箱的迟滞（3 格）：新音箱要明显更近才切换，避免在边界处来回跳。 */
    private static final double SWITCH_HYSTERESIS_SQ = 9.0;

    /** 玩家 → (session → 收听状态)。 */
    private static final Map<UUID, Map<Long, Listening>> PLAYER_SESSIONS =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** 播放中调整音量时，把该音箱的新音量同步给正在收听它的玩家。 */
    public static void pushVolume(SpeakerBlockEntity speaker, float activeVolume) {
        if (!(speaker.getLevel() instanceof ServerLevel level))
            return;
        BlockPos pos = speaker.getBlockPos();
        long session = speaker.getActiveSession();
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            if (player.level() != level)
                continue;
            Map<Long, Listening> tracked = PLAYER_SESSIONS.get(player.getUUID());
            Listening listening = tracked == null ? null : tracked.get(session);
            // 只有当前正跟着这只音箱的玩家才需要同步音量
            if (listening == null || !pos.equals(listening.pos))
                continue;
            listening.lastVolume = activeVolume;
            PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, pos, activeVolume));
        }
    }

    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PLAYER_SESSIONS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player))
            return;
        if (player.level().isClientSide)
            return;
        // 每 5 tick（0.25 秒）刷新一次
        if (player.tickCount % 5 != 0)
            return;

        Map<Long, Listening> tracked = PLAYER_SESSIONS.get(player.getUUID());
        List<SpeakerBlockEntity> playing = SpeakerRegistry.getPlaying(player.serverLevel());
        // 没有任何音箱在播、该玩家也没有收听记录：直接返回，避免每 5 tick 白跑一遍
        if (playing.isEmpty() && (tracked == null || tracked.isEmpty()))
            return;
        if (tracked == null)
            tracked = PLAYER_SESSIONS.computeIfAbsent(player.getUUID(), key -> new HashMap<>());

        // 每场播报只挑一只音箱：默认最近，当前跟着的那只享受 3 格迟滞
        Map<Long, SpeakerBlockEntity> chosen = new HashMap<>();
        Map<Long, Double> chosenScore = new HashMap<>();
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        for (SpeakerBlockEntity speaker : playing) {
            if (speaker.isMuted())
                continue;
            if (speaker.hearingFactor(px, py, pz) <= 0.0F)
                continue;
            long session = speaker.getActiveSession();
            double distance = speaker.distanceSq(px, py, pz);
            Listening known = tracked.get(session);
            boolean current = known != null && known.pos.equals(speaker.getBlockPos());
            double score = current ? distance - SWITCH_HYSTERESIS_SQ : distance;
            Double best = chosenScore.get(session);
            if (best == null || score < best) {
                chosen.put(session, speaker);
                chosenScore.put(session, score);
            }
        }

        for (Map.Entry<Long, SpeakerBlockEntity> entry : chosen.entrySet()) {
            long session = entry.getKey();
            SpeakerBlockEntity speaker = entry.getValue();
            BlockPos pos = speaker.getBlockPos();
            float volume = speaker.getActiveVolume();
            Listening known = tracked.get(session);

            if (known != null && known.pos.equals(pos)) {
                // 还是同一只音箱：只有音量变化才发包
                if (Float.compare(known.lastVolume, volume) != 0) {
                    known.lastVolume = volume;
                    PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, pos, volume));
                }
                continue;
            }

            // 新进入范围，或走到了另一只更近的音箱：让客户端把声源移过去（带已播进度）
            if (known == null)
                tracked.put(session, new Listening(session, pos, volume));
            else {
                known.pos = pos;
                known.lastVolume = volume;
            }
            float elapsedSeconds =
                (System.currentTimeMillis() - speaker.getPlaybackStartTime()) / 1000.0f;
            PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                session, speaker.getActiveTokens(), speaker.getActiveTitle(), speaker.getActiveStation(),
                volume, TrainBroadcastConfig.PITCH.get().floatValue(), speaker.getActivePriority(),
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsedSeconds,
                speaker.getActiveAudioSources(), pos));
        }

        // 走远 / 播报结束 / 音箱被停用：停掉该场播报
        Iterator<Map.Entry<Long, Listening>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Listening> entry = it.next();
            if (chosen.containsKey(entry.getKey()))
                continue;
            PacketDistributor.sendToPlayer(player,
                new AnnouncementStopPacket(entry.getKey(), entry.getValue().pos));
            it.remove();
        }
    }

    /** 客户端报告某场播报播放完毕：清掉该 session 的收听记录，便于重新进入时续播。 */
    public static void onSessionFinished(UUID playerId, long session) {
        Map<Long, Listening> tracked = PLAYER_SESSIONS.get(playerId);
        if (tracked != null)
            tracked.remove(session);
    }

    /** 是否还有玩家在听这场播报（用于决定能否清空音箱的播放状态）。 */
    public static boolean anyTracking(long session) {
        for (Map<Long, Listening> tracked : PLAYER_SESSIONS.values()) {
            if (tracked.containsKey(session))
                return true;
        }
        return false;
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
