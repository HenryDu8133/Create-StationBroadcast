package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

public record BroadcastHostPlayPacket(BlockPos hostPos, String station, String audioToken,
                                      List<SpeakerTarget> targets)
        implements CustomPacketPayload {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_TARGETS = 128;
    private static final AtomicLong NEXT_SESSION = new AtomicLong(1_000_000_000L);

    public static final Type<BroadcastHostPlayPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_play"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostPlayPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.station(), 128);
                buf.writeUtf(packet.audioToken(), 256);
                buf.writeVarInt(packet.targets().size());
                for (SpeakerTarget target : packet.targets()) {
                    buf.writeUtf(target.dimension().toString(), 256);
                    buf.writeBlockPos(target.pos());
                }
            },
            buf -> {
                BlockPos hostPos = buf.readBlockPos();
                String station = buf.readUtf(128);
                String audioToken = buf.readUtf(256);
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_TARGETS)
                    throw new DecoderException("Invalid broadcast target count: " + count);
                List<SpeakerTarget> targets = new ArrayList<>(count);
                for (int i = 0; i < count; i++)
                    targets.add(new SpeakerTarget(
                        ResourceLocation.parse(buf.readUtf(256)), buf.readBlockPos()));
                return new BroadcastHostPlayPacket(hostPos, station, audioToken, targets);
            });

    public BroadcastHostPlayPacket {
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
        String station = BroadcastHostPacketSupport.validateStation(packet.station());
        String audioToken = packet.audioToken() == null ? "" : packet.audioToken().trim();
        if (station == null || audioToken.isEmpty() || packet.targets().isEmpty()) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal("请先选择站点、预设音频和目标音箱"), true);
            return;
        }

        List<SpeakerBlockEntity> speakers = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SpeakerTarget target : packet.targets()) {
            String key = target.dimension() + "|" + target.pos().asLong();
            if (!seen.add(key))
                continue;
            SpeakerBlockEntity speaker = SpeakerRegistry.findLoaded(
                operator.server, target.dimension(), target.pos());
            if (speaker != null && speaker.isBoundTo(station))
                speakers.add(speaker);
        }
        if (speakers.isEmpty()) {
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
                "所选音箱已卸载，或未绑定频道“" + station + "”"), true);
            return;
        }

        List<String> tokens = List.of(audioToken);
        Map<String, PlayAnnouncementPacket.AudioSource> audioSources = new java.util.LinkedHashMap<>();
        RemoteAudioIndexManager.clipsForTokens(tokens).forEach((token, clip) ->
            audioSources.put(token, new PlayAnnouncementPacket.AudioSource(clip.url(), clip.hash())));
        if (audioSources.isEmpty()) {
            LOGGER.warn("TrainBroadcast host preview token not found in remote index: station={} token={}", station, audioToken);
            operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
                "远端音频索引里没有找到该预设，请先同步音频库"), true);
            return;
        }

        for (SpeakerBlockEntity speaker : speakers)
            speaker.triggerPlaying();

        long session = NEXT_SESSION.incrementAndGet();
        int listeners = 0;
        boolean operatorHeard = false;
        for (ServerPlayer player : operator.server.getPlayerList().getPlayers()) {
            SpeakerBlockEntity nearest = null;
            double nearestDistance = Double.MAX_VALUE;
            for (SpeakerBlockEntity speaker : speakers) {
                if (speaker.getLevel() != player.level() || !speaker.contains(player.blockPosition()))
                    continue;
                double distance = player.distanceToSqr(
                    speaker.getBlockPos().getX() + 0.5,
                    speaker.getBlockPos().getY() + 0.5,
                    speaker.getBlockPos().getZ() + 0.5);
                if (distance < nearestDistance) {
                    nearest = speaker;
                    nearestDistance = distance;
                }
            }
            if (nearest == null)
                continue;

            BlockPos pos = nearest.getBlockPos();
            PacketDistributor.sendToPlayer(player, new PlayAnnouncementPacket(
                session, tokens,
                TrainBroadcastConfig.VOLUME.get().floatValue(),
                TrainBroadcastConfig.PITCH.get().floatValue(),
                true, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0F, audioSources));
            listeners++;
            if (player == operator)
                operatorHeard = true;
        }

        if (!operatorHeard) {
            PacketDistributor.sendToPlayer(operator, new PlayAnnouncementPacket(
                session, tokens,
                TrainBroadcastConfig.VOLUME.get().floatValue(),
                TrainBroadcastConfig.PITCH.get().floatValue(),
                false, 0.0, 0.0, 0.0, 0.0F, audioSources));
        }
        LOGGER.info("TrainBroadcast host preview session={} station={} token={} speakers={} listeners={} operatorPreview={}",
            session, station, audioToken, speakers.size(), listeners, !operatorHeard);
        operator.displayClientMessage(net.minecraft.network.chat.Component.literal(
            "已向 " + speakers.size() + " 个音箱覆盖区域广播，在线听众：" + listeners
                + (operatorHeard ? "" : "，并向你发送了主机试听")), true);
    }

    public record SpeakerTarget(ResourceLocation dimension, BlockPos pos) {
    }
}
