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
                for (int i = 0; i < count; i++)
                    targets.add(new SpeakerTarget(
                        ResourceLocation.parse(buf.readUtf(256)), buf.readBlockPos()));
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
        List<String> stations = packet.stations().stream()
            .map(BroadcastHostPacketSupport::validateStation)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        String audioToken = packet.audioToken() == null ? "" : packet.audioToken().trim();
        String promptToken = packet.promptToken() == null ? "" : packet.promptToken().trim();
        if (stations.isEmpty() || audioToken.isEmpty()) {
            UiToastPacket.show(operator, "请先选择站点、预设音频和目标音箱", true);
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
        // 手动广播统一加基数，确保任何档位都高于自动播报
        int effectivePriority = TrainBroadcast.MANUAL_PRIORITY_BASE + packet.priority();
        for (SpeakerBlockEntity speaker : resolvedSpeakers.values()) {
            // 已停用的音箱直接跳过
            if (speaker.isMuted()) {
                muted++;
                continue;
            }
            // 正在播放相同或更高优先级的广播时不打断它，只跳过这个音箱
            if (speaker.isPlayingAudio() && speaker.getActivePriority() >= effectivePriority) {
                blocked++;
                continue;
            }
            speakers.add(speaker);
        }
        if (speakers.isEmpty() && (blocked > 0 || muted > 0)) {
            UiToastPacket.show(operator, muted == resolvedSpeakers.size() && muted > 0
                ? "目标区域的音箱均已停用，本次已跳过"
                : "目标区域正在播放相同或更高优先级的广播，本次已跳过", true);
            return;
        }
        LOGGER.debug("TrainBroadcast 手动广播 档位={} 实际优先级={} 目标音箱={} 跳过(高优先级)={} 跳过(已停用)={}",
            packet.priority(), effectivePriority, speakers.size(), blocked, muted);

        List<String> tokens = new ArrayList<>(2);
        if (!promptToken.isEmpty())
            tokens.add(promptToken);
        tokens.add(audioToken);
        // 对齐到音频索引里的实际文件名
        tokens = RemoteAudioIndexManager.canonicalTokens(tokens);
        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty()) {
            LOGGER.debug("TrainBroadcast host preview token not found in remote index: stations={} token={}", stations, audioToken);
            UiToastPacket.show(operator, "远端音频索引里没有找到该预设，请先同步音频库", true);
            return;
        }

        long session = NEXT_SESSION.incrementAndGet();
        long startTime = System.currentTimeMillis();
        String title = "手动播报" + priorityLabel(packet.priority());
        for (String station : stations)
            com.trainbroadcast.BroadcastLog.add(station, "手动播放" + priorityLabel(packet.priority())
                + " " + audioToken);

        // 主机总音量（控制台没有推子时按站点编号从主机读取）
        float masterVolume = 1.0F;
        if (operator.level().getBlockEntity(packet.hostPos())
                instanceof com.trainbroadcast.block.entity.BroadcastHostBlockEntity hostBe) {
            masterVolume = hostBe.getMasterVolume();
        } else if (operator.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            masterVolume = com.trainbroadcast.BroadcastHostRegistry.masterVolumeFor(serverLevel, stations.get(0));
        }
        float baseVolume = TrainBroadcastConfig.VOLUME.get().floatValue() * masterVolume;

        // 记录播放状态到音箱中，方便后续同步
        for (SpeakerBlockEntity speaker : speakers) {
            speaker.triggerPlaying();
            speaker.setActivePlayback(session, tokens, title, stations.get(0), audioSources, startTime,
                baseVolume * speaker.getVolume(), effectivePriority);
        }

        // 每位听众每场播报只用离自己最近的那只音箱开一个声源：
        // 重叠区域不会出现两份相同音频，走路换音箱时客户端只移动声源、不重播。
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
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0F, audioSources, pos));
            listeners.add(player.getUUID());
        }

        LOGGER.debug("TrainBroadcast host preview session={} stations={} token={} priority={} speakers={} listeners={}",
            session, stations, audioToken, packet.priority(), speakers.size(), listeners.size());
        boolean failed = speakers.isEmpty();
        String result = failed ? "当前选区没有在线音箱，无法播放"
            : "已向 " + speakers.size() + " 个音箱覆盖区域广播，当前在线听众：" + listeners.size()
                + (blocked > 0 ? "（" + blocked + " 个音箱正在播更高优先级内容，已跳过）" : "");
        UiToastPacket.show(operator, result, failed);
    }

    /** 优先级的中文后缀，用于标题与日志；0 级不显示。 */
    public static String priorityLabel(int priority) {
        return switch (priority) {
            case 1 -> "·重要";
            case 2 -> "·优先";
            case 3 -> "·紧急";
            default -> "";
        };
    }

    public record SpeakerTarget(ResourceLocation dimension, BlockPos pos) {
    }
}
