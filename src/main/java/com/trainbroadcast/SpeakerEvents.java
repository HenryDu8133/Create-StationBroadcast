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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.trainbroadcast.block.SpeakerBlockEntity;

/**
 * 服务端收听逻辑（按音箱多声源）。
 *
 * <p>每只正在播放的音箱就是一个独立声源：玩家进入它的可听范围就下发一次播放包
 * （带上音箱坐标与已播进度），走出去就停掉这一只。玩家在重叠区域会同时收到多只
 * 音箱的声源，距离衰减由声音引擎负责，因此“从一个音箱区域走到另一个”不需要任何
 * 切换判断。
 *
 * <p>另外负责音箱物品的右键交互。
 */
public class SpeakerEvents {

    /** 玩家正在收听的某只音箱：session + 上次下发的音量。 */
    private static final class Listening {
        final long session;
        float lastVolume;

        Listening(long session, float lastVolume) {
            this.session = session;
            this.lastVolume = lastVolume;
        }
    }

    /** 玩家 → (音箱坐标 → 收听状态)。 */
    private static final Map<UUID, Map<BlockPos, Listening>> PLAYER_SOURCES =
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
            Map<BlockPos, Listening> tracked = PLAYER_SOURCES.get(player.getUUID());
            Listening listening = tracked == null ? null : tracked.get(pos);
            // 只有真正在听这只音箱的玩家才需要同步音量（重叠区域合并后可能已换用别的音箱）
            if (listening == null || listening.session != session)
                continue;
            listening.lastVolume = activeVolume;
            PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, pos, activeVolume));
        }
    }

    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PLAYER_SOURCES.remove(event.getEntity().getUUID());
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

        Map<BlockPos, Listening> tracked =
            PLAYER_SOURCES.computeIfAbsent(player.getUUID(), key -> new HashMap<>());

        List<SpeakerBlockEntity> audible = new ArrayList<>();
        Set<BlockPos> keep = new HashSet<>();
        for (SpeakerBlockEntity speaker : SpeakerRegistry.getPlaying(player.serverLevel())) {
            if (speaker.isMuted())
                continue;
            if (speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) <= 0.0F)
                continue;
            audible.add(speaker);
            // 已经在收听这只音箱、且还是同一场播报：合并时优先保留，避免边界处反复重开音频
            Listening known = tracked.get(speaker.getBlockPos());
            if (known != null && known.session == speaker.getActiveSession())
                keep.add(speaker.getBlockPos());
        }

        // 重叠区域的音箱合并成一只出声，避免同一份音频从多只音箱叠出
        Set<BlockPos> seen = new HashSet<>();
        for (SpeakerBlockEntity speaker : SpeakerZones.representatives(player, audible, keep)) {
            BlockPos pos = speaker.getBlockPos();
            long session = speaker.getActiveSession();
            float volume = speaker.getActiveVolume();
            seen.add(pos);

            Listening known = tracked.get(pos);
            if (known != null && known.session == session) {
                // 同一只音箱、同一场播报：只有音量变化才发包
                if (Float.compare(known.lastVolume, volume) != 0) {
                    known.lastVolume = volume;
                    PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, pos, volume));
                }
                continue;
            }

            // 新进入这只音箱的范围（或它开始了新一场播报）：下发播放包，按已播进度对齐
            tracked.put(pos, new Listening(session, volume));
            float elapsedSeconds =
                (System.currentTimeMillis() - speaker.getPlaybackStartTime()) / 1000.0f;
            PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                session, speaker.getActiveTokens(), speaker.getActiveTitle(), speaker.getActiveStation(),
                volume, TrainBroadcastConfig.PITCH.get().floatValue(), speaker.getActivePriority(),
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, elapsedSeconds,
                speaker.getActiveAudioSources(), pos));
        }

        // 走远 / 音箱停止 / 被停用：停掉这一只声源
        Iterator<Map.Entry<BlockPos, Listening>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Listening> entry = it.next();
            if (seen.contains(entry.getKey()))
                continue;
            PacketDistributor.sendToPlayer(player,
                new AnnouncementStopPacket(entry.getValue().session, entry.getKey()));
            it.remove();
        }
    }

    /** 客户端报告某场播报播放完毕：清掉该 session 的收听记录，便于重新进入时续播。 */
    public static void onSessionFinished(UUID playerId, long session) {
        Map<BlockPos, Listening> tracked = PLAYER_SOURCES.get(playerId);
        if (tracked != null)
            tracked.values().removeIf(listening -> listening.session == session);
    }

    /** 是否还有玩家在听这场播报（用于决定能否清空音箱的播放状态）。 */
    public static boolean anyTracking(long session) {
        for (Map<BlockPos, Listening> tracked : PLAYER_SOURCES.values()) {
            for (Listening listening : tracked.values())
                if (listening.session == session)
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
