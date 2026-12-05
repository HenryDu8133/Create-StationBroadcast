package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.AutoPlayManager;
import com.trainbroadcast.BroadcastHostProfileManager;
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

public record BroadcastConsoleAutoPlayPacket(BlockPos consolePos, boolean enabled, int intervalSeconds,
                                             List<Entry> entries) implements CustomPacketPayload {

    private static final int MAX_ENTRIES = 128;
    private static final int MAX_REGIONS = 64;

    public static final Type<BroadcastConsoleAutoPlayPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_autoplay"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleAutoPlayPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastConsoleAutoPlayPacket::encode, BroadcastConsoleAutoPlayPacket::decode);

    public BroadcastConsoleAutoPlayPacket {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    public record Entry(String token, String promptToken, List<String> regions, boolean enabled) {
        public Entry {
            token = token == null ? "" : token;
            promptToken = promptToken == null ? "" : promptToken;
            regions = regions == null ? List.of() : List.copyOf(regions);
        }
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastConsoleAutoPlayPacket packet) {
        buf.writeBlockPos(packet.consolePos());
        buf.writeBoolean(packet.enabled());
        buf.writeVarInt(packet.intervalSeconds());
        buf.writeVarInt(packet.entries().size());
        for (Entry entry : packet.entries()) {
            buf.writeUtf(safe(entry.token(), 256), 256);
            buf.writeUtf(safe(entry.promptToken(), 256), 256);
            buf.writeBoolean(entry.enabled());
            buf.writeVarInt(entry.regions().size());
            for (String region : entry.regions())
                buf.writeUtf(safe(region, 128), 128);
        }
    }

    private static BroadcastConsoleAutoPlayPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        boolean enabled = buf.readBoolean();
        int interval = buf.readVarInt();
        int count = readCount(buf, MAX_ENTRIES);
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String token = buf.readUtf(256);
            String promptToken = buf.readUtf(256);
            boolean entryEnabled = buf.readBoolean();
            int regionCount = readCount(buf, MAX_REGIONS);
            List<String> regions = new ArrayList<>(regionCount);
            for (int j = 0; j < regionCount; j++)
                regions.add(buf.readUtf(128));
            entries.add(new Entry(token, promptToken, regions, entryEnabled));
        }
        return new BroadcastConsoleAutoPlayPacket(pos, enabled, interval, entries);
    }

    private static int readCount(RegistryFriendlyByteBuf buf, int max) {
        int count = buf.readVarInt();
        if (count < 0 || count > max)
            throw new DecoderException("Invalid broadcast console auto-play count: " + count);
        return count;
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

    public static void handle(BroadcastConsoleAutoPlayPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(player, packet.consolePos()))
                return;
            if (!(player.level().getBlockEntity(packet.consolePos()) instanceof BroadcastConsoleBlockEntity console))
                return;
            String stationId = console.getStationId() == null ? "" : console.getStationId().trim();
            if (stationId.isEmpty()) {
                UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.bind_station_first"), true);
                return;
            }

            List<String> allowedRegions = new ArrayList<>(
                BroadcastConsoleBlock.coveredStations(player.server, stationId));
            if (!allowedRegions.contains(StationDirectory.HALL_REGION))
                allowedRegions.add(StationDirectory.HALL_REGION);

            List<BroadcastHostProfileManager.AutoPlayEntry> sanitized = new ArrayList<>();
            for (Entry entry : packet.entries()) {
                String token = entry.token() == null ? "" : entry.token().trim();
                if (token.isEmpty())
                    continue;
                List<String> regions = new ArrayList<>();
                for (String region : entry.regions()) {
                    if (region != null && !region.isBlank()
                            && allowedRegions.contains(region) && !regions.contains(region))
                        regions.add(region);
                    if (regions.size() >= MAX_REGIONS)
                        break;
                }
                if (regions.isEmpty())
                    continue;
                BroadcastHostProfileManager.AutoPlayEntry copy = new BroadcastHostProfileManager.AutoPlayEntry();
                copy.token = token;
                copy.promptToken = entry.promptToken() == null ? "" : entry.promptToken().trim();
                copy.regions = regions;
                copy.enabled = entry.enabled();
                sanitized.add(copy);
                if (sanitized.size() >= MAX_ENTRIES)
                    break;
            }

            BroadcastHostProfileManager.INSTANCE.saveAutoPlaySettings(stationId, packet.enabled(),
                packet.intervalSeconds(), sanitized);
            AutoPlayManager.reset(stationId);
            BroadcastConsoleBlock.sendOpen(player, packet.consolePos());
            UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.autoplay_saved"), false);
        });
    }
}
