package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.TrainBroadcastConfig;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;
import com.trainbroadcast.block.SpeakerBlockEntity;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostPlayPacket(BlockPos hostPos, List<String> stations, String audioToken,
                                      String promptToken, int priority, List<SpeakerTarget> targets)
        implements CustomPacketPayload {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_STATIONS = 32;
    private static final int MAX_TARGETS = 128;
    private static final int MAX_PRIORITY = 3;
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1_000_000_000L);

    public static final Type<BroadcastHostPlayPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_play"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostPlayPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeVarInt(packet.stations().size());
                for (String station : packet.stations())
                    buf.writeUtf(station, 128);
                buf.writeUtf(packet.audioToken(), 256);
                buf.writeUtf(packet.promptToken() == null ? "" : packet.promptToken(), 256);
                buf.writeVarInt(packet.priority());
                buf.writeVarInt(packet.targets().size());
                for (SpeakerTarget target : packet.targets()) {
                    buf.writeUtf(target.dimension().toString(), 256);
                    buf.writeBlockPos(target.pos());
                }
            },
            buf -> {
                BlockPos hostPos = buf.readBlockPos();
                int stationCount = buf.readVarInt();
                if (stationCount < 0 || stationCount > MAX_STATIONS)
                    throw new DecoderException("Invalid broadcast station count: " + stationCount);
                List<String> stations = new ArrayList<>(stationCount);
                for (int i = 0; i < stationCount; i++)
                    stations.add(buf.readUtf(128));
                String audioToken = buf.readUtf(256);
                String promptToken = buf.readUtf(256);
                int priority = buf.readVarInt();
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_TARGETS)
                    throw new DecoderException("Invalid broadcast target count: " + count);
                List<SpeakerTarget> targets = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    String dimension = buf.readUtf(256);
                    ResourceLocation dimensionId;
                    try {
                        dimensionId = ResourceLocation.parse(dimension);
                    } catch (RuntimeException e) {
                        throw new DecoderException("Invalid broadcast target dimension: " + dimension);
                    }
                    targets.add(new SpeakerTarget(dimensionId, buf.readBlockPos()));
                }
                return new BroadcastHostPlayPacket(hostPos, stations, audioToken, promptToken, priority, targets);
            });

    public BroadcastHostPlayPacket {
        stations = List.copyOf(stations);
        priority = Math.max(0, Math.min(MAX_PRIORITY, priority));
        targets = List.copyOf(targets);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostPlayPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> play(packet, context));
    }

    private static void play(BroadcastHostPlayPacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer operator)
                || !BroadcastHostPacketSupport.canUseHost(operator, packet.hostPos()))
            return;
        if (BroadcastHostPacketSupport.isThrottled(operator, "host_play", 250L))
            return;
        List<String> stations = packet.stations().stream()
            .map(BroadcastHostPacketSupport::validateStation)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        String audioToken = packet.audioToken() == null ? "" : packet.audioToken().trim();
        String promptToken = packet.promptToken() == null ? "" : packet.promptToken().trim();
        if (stations.isEmpty() || audioToken.isEmpty()) {
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.play_select_required"), true);
            return;
        }

        Map<String, SpeakerBlockEntity> resolvedSpeakers = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (SpeakerTarget target : packet.targets()) {
            String key = target.dimension() + "|" + target.pos().asLong();
            if (!seen.add(key))
                continue;
            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(
                operator.server, target.dimension(), target.pos());
            if (speaker != null && stations.stream().anyMatch(speaker::isBoundTo))
                resolvedSpeakers.put(key, speaker);
        }
        for (String station : stations) {
            for (SpeakerBlockEntity speaker : SpeakerRegistry.getSpeakersFor(station)) {
                String key = speaker.getLevel().dimension().location() + "|" + speaker.getBlockPos().asLong();
                resolvedSpeakers.putIfAbsent(key, speaker);
            }
        }
        List<SpeakerBlockEntity> speakers = new ArrayList<>();
        int blocked = 0;
        int muted = 0;
        int effectivePriority = TrainBroadcast.MANUAL_PRIORITY_BASE + packet.priority();
        for (SpeakerBlockEntity speaker : resolvedSpeakers.values()) {
            if (speaker.isMuted()) {
                muted++;
                continue;
            }
            if (speaker.isPlayingAudio() && speaker.getActivePriority() >= effectivePriority) {
                blocked++;
                continue;
            }
            speakers.add(speaker);
        }
        if (speakers.isEmpty() && (blocked > 0 || muted > 0)) {
            UiToastPacket.show(operator, Component.translatable(
                muted == resolvedSpeakers.size() && muted > 0
                    ? "create_stationbroadcast.toast.play_all_muted"
                    : "create_stationbroadcast.toast.play_priority_blocked"), true);
            return;
        }
        speakers = SpeakerRegistry.limitTargets(speakers);
        LOGGER.debug("TrainBroadcast manual broadcast tier={} effectivePriority={} targetSpeakers={} skipped(highPriority)={} skipped(muted)={}",
            packet.priority(), effectivePriority, speakers.size(), blocked, muted);

        List<String> tokens = new ArrayList<>(2);
        if (!promptToken.isEmpty())
            tokens.add(promptToken);
        tokens.add(audioToken);
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);
        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty()) {
            LOGGER.debug("TrainBroadcast host preview token not found in remote index: stations={} token={}", stations, audioToken);
            UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.play_preset_not_in_index"), true);
            return;
        }

        long session = NEXT_SESSION.incrementAndGet();
        long startTime = System.currentTimeMillis();
        String title = Component.translatable("create_stationbroadcast.toast.title_manual").getString()
            + priorityLabel(packet.priority());
        for (String station : stations)
            com.trainbroadcast.BroadcastLog.add(station, Component.translatable(
                "create_stationbroadcast.toast.log_manual_play",
                priorityLabel(packet.priority()), audioToken));

        float masterVolume = 1.0F;
        if (operator.level().getBlockEntity(packet.hostPos())
                instanceof com.trainbroadcast.block.entity.BroadcastHostBlockEntity hostBe) {
            masterVolume = hostBe.getMasterVolume();
        } else if (operator.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            masterVolume = com.trainbroadcast.BroadcastHostRegistry.masterVolumeFor(serverLevel, stations.get(0));
        }
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * masterVolume;

        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, title, stations.get(0), audioSources, startTime,
                baseVolume * speaker.getVolume(), effectivePriority);
        }

        java.util.Set<java.util.UUID> listeners = new java.util.HashSet<>();
        for (ServerPlayer player : operator.server.getPlayerList().getPlayers()) {
            SpeakerBlockEntity nearest = null;
            double bestDistance = Double.MAX_VALUE;
            for (SpeakerBlockEntity speaker : speakers) {
                if (speaker.getLevel() != player.level())
                    continue;
                if (speaker.hearingFactor(player.getX(), player.getY(), player.getZ()) <= 0.0F)
                    continue;
                double distance = speaker.distanceSq(player.getX(), player.getY(), player.getZ());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    nearest = speaker;
                }
            }
            if (nearest == null)
                continue;
            BlockPos pos = nearest.getBlockPos();
            float volume = baseVolume * nearest.getVolume();
            PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                session, tokens, title, stations.get(0), volume,
                TrainBroadcastConfig.PITCH.get().floatValue(), effectivePriority,
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0F,
                (float) SpeakerBlockEntity.rangeRadius(), audioSources, pos));
            listeners.add(player.getUUID());
        }

        LOGGER.debug("TrainBroadcast host preview session={} stations={} token={} priority={} speakers={} listeners={}",
            session, stations, audioToken, packet.priority(), speakers.size(), listeners.size());
        boolean failed = speakers.isEmpty();
        Component result;
        if (failed) {
            result = Component.translatable("create_stationbroadcast.toast.play_no_online_speakers");
        } else {
            result = Component.translatable("create_stationbroadcast.toast.play_success",
                speakers.size(), listeners.size());
            if (blocked > 0)
                result = Component.empty().append(result).append(Component.translatable(
                    "create_stationbroadcast.toast.play_success_blocked_suffix", blocked));
        }
        UiToastPacket.show(operator, result, failed);
    }

    public static String priorityLabel(int priority) {
        return switch (priority) {
            case 1 -> Component.translatable("create_stationbroadcast.toast.priority_important").getString();
            case 2 -> Component.translatable("create_stationbroadcast.toast.priority_high").getString();
            case 3 -> Component.translatable("create_stationbroadcast.toast.priority_urgent").getString();
            default -> "";
        };
    }

    public record SpeakerTarget(ResourceLocation dimension, BlockPos pos) {
    }
}
