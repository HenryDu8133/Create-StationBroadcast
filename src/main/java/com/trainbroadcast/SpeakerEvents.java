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

public class SpeakerEvents {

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

    private static final double SWITCH_HYSTERESIS_SQ = 9.0;

    private static final Map<UUID, Map<Long, Listening>> PLAYER_SESSIONS =
        new java.util.concurrent.ConcurrentHashMap<>();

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

    public static void clear() {
        PLAYER_SESSIONS.clear();
    }

    @SubscribeEvent
    public void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player))
            return;
        if (player.level().isClientSide)
            return;
        if (player.tickCount % 5 != 0)
            return;

        Map<Long, Listening> tracked = PLAYER_SESSIONS.get(player.getUUID());
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        List<SpeakerBlockEntity> playing = SpeakerRegistry.getPlayingNear(
            player.serverLevel(), px, pz, SpeakerBlockEntity.rangeRadius());
        if (playing.isEmpty() && (tracked == null || tracked.isEmpty()))
            return;
        if (tracked == null)
            tracked = PLAYER_SESSIONS.computeIfAbsent(player.getUUID(), key -> new HashMap<>());

        Map<Long, SpeakerBlockEntity> chosen = new HashMap<>();
        Map<Long, Double> chosenScore = new HashMap<>();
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
                if (Float.compare(known.lastVolume, volume) != 0) {
                    known.lastVolume = volume;
                    PacketDistributor.sendToPlayer(player, new AnnouncementVolumePacket(session, pos, volume));
                }
                continue;
            }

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
                (float) SpeakerBlockEntity.rangeRadius(), speaker.getActiveAudioSources(), pos));
        }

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

    public static void onSessionFinished(UUID playerId, long session) {
        Map<Long, Listening> tracked = PLAYER_SESSIONS.get(playerId);
        if (tracked != null)
            tracked.remove(session);
    }

    public static boolean hasTrackedSession(UUID playerId, long session) {
        Map<Long, Listening> tracked = PLAYER_SESSIONS.get(playerId);
        return tracked != null && tracked.containsKey(session);
    }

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
            if (server) {
                SpeakerItem.clearBindings(stack);
                player.displayClientMessage(Component.translatable("create_stationbroadcast.status.binding_cleared"), true);
            }
            event.setCanceled(true);
            return;
        }
    }
}
