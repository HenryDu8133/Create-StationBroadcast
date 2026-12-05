package com.trainbroadcast.network;

import com.trainbroadcast.BroadcastHostProfileManager;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.entity.BroadcastHostBlockEntity;
import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;

public record BroadcastHostUpdateConfigPacket(BlockPos pos, String stationId, String chineseName,
                                              String sourceUrl, List<String> selectedStations,
                                              String selectedPresetToken) implements CustomPacketPayload {

    private static final int MAX_SELECTED_STATIONS = 64;
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final Type<BroadcastHostUpdateConfigPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_update_config"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostUpdateConfigPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastHostUpdateConfigPacket::encode, BroadcastHostUpdateConfigPacket::decode);

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastHostUpdateConfigPacket packet) {
        buf.writeBlockPos(packet.pos());
        buf.writeUtf(packet.stationId(), 256);
        buf.writeUtf(packet.chineseName(), 256);
        buf.writeUtf(packet.sourceUrl(), 512);
        buf.writeVarInt(packet.selectedStations().size());
        for (String station : packet.selectedStations())
            buf.writeUtf(station, 128);
        buf.writeUtf(packet.selectedPresetToken(), 256);
    }

    private static BroadcastHostUpdateConfigPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        String stationId = buf.readUtf(256);
        String chineseName = buf.readUtf(256);
        String sourceUrl = buf.readUtf(512);
        int count = Math.max(0, Math.min(buf.readVarInt(), MAX_SELECTED_STATIONS));
        List<String> selectedStations = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
            selectedStations.add(buf.readUtf(128));
        String selectedPresetToken = buf.readUtf(256);
        return new BroadcastHostUpdateConfigPacket(pos, stationId, chineseName, sourceUrl, selectedStations, selectedPresetToken);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostUpdateConfigPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player == null) return;
            // Only the operator standing next to the host may save the config, to prevent remote edits by any player
            if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)
                    || !BroadcastHostPacketSupport.canUseHost(serverPlayer, packet.pos()))
                return;
            Level level = player.level();
            if (level == null || !level.isLoaded(packet.pos())) {
                LOGGER.debug("Broadcast host save ignored: level unavailable or host chunk not loaded at {}", packet.pos());
                return;
            }

            BlockEntity be = level.getBlockEntity(packet.pos());
            if (be instanceof BroadcastHostBlockEntity hostBe) {
                // The remote audio address is an admin setting: non-admins keep the server-saved value and cannot change it
                String sourceUrl = packet.sourceUrl();
                if (!player.hasPermissions(2)) {
                    BroadcastHostProfileManager.HostProfile current =
                        BroadcastHostProfileManager.INSTANCE.getProfile(hostBe.getStationId());
                    sourceUrl = current == null || current.sourceUrl == null ? "" : current.sourceUrl;
                }
                LOGGER.debug("Saving broadcast host config at {} stationId='{}' chineseName='{}' sourceUrl='{}' selectedStations={} preset='{}'",
                    packet.pos(), packet.stationId(), packet.chineseName(), sourceUrl,
                    packet.selectedStations().size(), packet.selectedPresetToken());
                BroadcastHostProfileManager.AppliedProfile applied =
                    BroadcastHostProfileManager.INSTANCE.applyProfileToHost(
                        player.getServer(), hostBe, packet.stationId(), packet.chineseName(),
                        sourceUrl, packet.selectedStations(), packet.selectedPresetToken());
                level.sendBlockUpdated(packet.pos(), be.getBlockState(), be.getBlockState(), 3);
                PacketDistributor.sendToPlayer((net.minecraft.server.level.ServerPlayer) player,
                    new BroadcastHostConfigDataPacket(
                        packet.pos(),
                        applied.stationId,
                        applied.chineseName,
                        applied.sourceUrl,
                        applied.selectedStations,
                        applied.selectedPresetToken,
                        net.minecraft.network.chat.Component.translatable(applied.reusedExistingProfile
                            ? "create_stationbroadcast.host.notice.profile_reused"
                            : "create_stationbroadcast.host.notice.config_saved")));
            } else {
                LOGGER.debug("Broadcast host save ignored: block entity at {} is {}", packet.pos(),
                    be == null ? "null" : be.getClass().getName());
            }
        });
    }
}
