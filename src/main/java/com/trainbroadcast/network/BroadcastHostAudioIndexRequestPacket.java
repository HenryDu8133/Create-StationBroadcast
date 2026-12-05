package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.RemoteAudioIndexManager;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostAudioIndexRequestPacket(BlockPos hostPos, String sourceUrl)
        implements CustomPacketPayload {

    public static final Type<BroadcastHostAudioIndexRequestPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_audio_index_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostAudioIndexRequestPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeUtf(packet.sourceUrl(), 512);
            },
            buf -> new BroadcastHostAudioIndexRequestPacket(buf.readBlockPos(), buf.readUtf(512)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostAudioIndexRequestPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.hostPos())) {
                send(player, packet.hostPos(), new RemoteAudioIndexManager.RefreshResult(
                    false, false, packet.sourceUrl(), "", java.util.Map.of(),
                    Component.translatable("create_stationbroadcast.audio.move_closer")));
                return;
            }
            if (!player.hasPermissions(2)) {
                send(player, packet.hostPos(), new RemoteAudioIndexManager.RefreshResult(
                    false, false, packet.sourceUrl(), "", java.util.Map.of(),
                    Component.translatable("create_stationbroadcast.audio.admin_only")));
                return;
            }
            if (BroadcastHostPacketSupport.isThrottled(player, "audio_index", 3000L)) {
                send(player, packet.hostPos(), new RemoteAudioIndexManager.RefreshResult(
                    false, false, packet.sourceUrl(), "", java.util.Map.of(),
                    Component.translatable("create_stationbroadcast.audio.refresh_too_frequent")));
                return;
            }

            RemoteAudioIndexManager.refresh(packet.sourceUrl()).whenComplete((result, error) -> {
                RemoteAudioIndexManager.RefreshResult response = error == null && result != null
                    ? result
                    : new RemoteAudioIndexManager.RefreshResult(
                        false, false, packet.sourceUrl(), "", java.util.Map.of(),
                        Component.translatable("create_stationbroadcast.audio.read_failed"));
                player.server.execute(() -> send(player, packet.hostPos(), response));
            });
        });
    }

    private static void send(ServerPlayer player, BlockPos pos, RemoteAudioIndexManager.RefreshResult result) {
        PacketDistributor.sendToPlayer(player, new BroadcastHostAudioIndexDataPacket(
            pos, result.success(), result.sourceUrl(), result.version(), result.categorizedTokens(), result.notice()));
    }
}
