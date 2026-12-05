package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.ConsoleAnnouncementDispatcher;
import com.trainbroadcast.StationDirectory;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.block.BroadcastConsoleBlock;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleAutoPlayTestPacket(BlockPos consolePos, String token, String promptToken,
                                                 List<String> regions)
        implements CustomPacketPayload {

    private static final int MAX_REGIONS = 64;

    public static final Type<BroadcastConsoleAutoPlayTestPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_autoplay_test"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleAutoPlayTestPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastConsoleAutoPlayTestPacket::encode, BroadcastConsoleAutoPlayTestPacket::decode);

    public BroadcastConsoleAutoPlayTestPacket {
        token = token == null ? "" : token;
        promptToken = promptToken == null ? "" : promptToken;
        regions = regions == null ? List.of() : List.copyOf(regions);
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastConsoleAutoPlayTestPacket packet) {
        buf.writeBlockPos(packet.consolePos());
        buf.writeUtf(safe(packet.token(), 256), 256);
        buf.writeUtf(safe(packet.promptToken(), 256), 256);
        buf.writeVarInt(packet.regions().size());
        for (String region : packet.regions())
            buf.writeUtf(safe(region, 128), 128);
    }

    private static BroadcastConsoleAutoPlayTestPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        String token = buf.readUtf(256);
        String promptToken = buf.readUtf(256);
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_REGIONS)
            throw new DecoderException("Invalid auto-play test region count: " + count);
        List<String> regions = new ArrayList<>(count);
        for (int i = 0; i < count; i++)
            regions.add(buf.readUtf(128));
        return new BroadcastConsoleAutoPlayTestPacket(pos, token, promptToken, regions);
    }

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleAutoPlayTestPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.consolePos()))
                return;
            if (!(player.level().getBlockEntity(packet.consolePos()) instanceof BroadcastConsoleBlockEntity console))
                return;
            if (BroadcastHostPacketSupport.isThrottled(player, "autoplay_test", 500L))
                return;
            String stationId = console.getStationId() == null ? "" : console.getStationId().trim();
            if (stationId.isEmpty())
                return;
            String token = packet.token().trim();
            if (token.isEmpty())
                return;

            List<String> allowedRegions = new ArrayList<>(
                BroadcastConsoleBlock.coveredStations(player.server, stationId));
            if (!allowedRegions.contains(StationDirectory.HALL_REGION))
                allowedRegions.add(StationDirectory.HALL_REGION);

            List<String> regions = new ArrayList<>();
            for (String region : packet.regions()) {
                if (region != null && allowedRegions.contains(region) && !regions.contains(region))
                    regions.add(region);
            }
            if (regions.isEmpty()) {
                UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.select_region_first"), true);
                return;
            }

            List<String> tokens = new ArrayList<>(2);
            String prompt = packet.promptToken().trim();
            if (!prompt.isEmpty())
                tokens.add(prompt);
            tokens.add(token);
            ConsoleAnnouncementDispatcher.DispatchResult result = ConsoleAnnouncementDispatcher.autoPlay(
                player.server, regions, tokens,
                Component.translatable("create_stationbroadcast.toast.title_testplay", token).getString());
            if (result.speakers() > 0)
                UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.testplay_sent",
                    result.speakers()), false);
            else
                UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.testplay_failed"), true);
        });
    }
}
