package com.trainbroadcast.network;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import com.trainbroadcast.CreateStationResolver;
import com.trainbroadcast.ModBlocks;
import com.trainbroadcast.SpeakerRegistry;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleStopPacket(BlockPos consolePos) implements CustomPacketPayload {

    public static final Type<BroadcastConsoleStopPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_stop"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleStopPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> buf.writeBlockPos(packet.consolePos()),
            buf -> new BroadcastConsoleStopPacket(buf.readBlockPos()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleStopPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.consolePos()))
                return;
            if (BroadcastHostPacketSupport.isThrottled(player, "console_stop", 300L))
                return;
            if (!player.level().getBlockState(packet.consolePos()).is(ModBlocks.BROADCAST_CONSOLE.get()))
                return;
            if (!(player.level().getBlockEntity(packet.consolePos())
                    instanceof BroadcastConsoleBlockEntity console))
                return;
            String stationId = console.getStationId();
            if (stationId == null || stationId.isBlank())
                return;

            String filter = stationId.trim().toLowerCase(Locale.ROOT);
            Set<Long> sessions = new HashSet<>();
            for (String station : CreateStationResolver.collectStationNames(player.server)) {
                if (station == null || !station.toLowerCase(Locale.ROOT).contains(filter))
                    continue;
                for (SpeakerBlockEntity speaker : SpeakerRegistry.getSpeakersFor(station)) {
                    long session = speaker.getActiveSession();
                    if (session != -1L)
                        sessions.add(session);
                    speaker.clearActivePlayback();
                }
            }
            for (long session : sessions)
                PacketDistributor.sendToAllPlayers(new AnnouncementStopPacket(session, BlockPos.ZERO));
            UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.station_broadcast_stopped"), false);
        });
    }
}
