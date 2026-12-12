package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.BroadcastHostProfileManager;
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

public record BroadcastConsoleBgmPacket(BlockPos consolePos, boolean enabled, int mode, int duckPercent,
                                        boolean silent, List<Entry> entries) implements CustomPacketPayload {

    private static final int MAX_ENTRIES = BroadcastHostProfileManager.MAX_BGM_ENTRIES;

    public static final Type<BroadcastConsoleBgmPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_bgm"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleBgmPacket> STREAM_CODEC =
        StreamCodec.of(BroadcastConsoleBgmPacket::encode, BroadcastConsoleBgmPacket::decode);

    public BroadcastConsoleBgmPacket {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    public record Entry(String token, int volumePercent, boolean enabled) {
        public Entry {
            token = token == null ? "" : token;
        }
    }

    private static void encode(RegistryFriendlyByteBuf buf, BroadcastConsoleBgmPacket packet) {
        buf.writeBlockPos(packet.consolePos());
        buf.writeBoolean(packet.enabled());
        buf.writeVarInt(packet.mode());
        buf.writeVarInt(packet.duckPercent());
        buf.writeBoolean(packet.silent());
        buf.writeVarInt(packet.entries().size());
        for (Entry entry : packet.entries()) {
            buf.writeUtf(safe(entry.token(), 256), 256);
            buf.writeVarInt(entry.volumePercent());
            buf.writeBoolean(entry.enabled());
        }
    }

    private static BroadcastConsoleBgmPacket decode(RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        boolean enabled = buf.readBoolean();
        int mode = buf.readVarInt();
        int duckPercent = buf.readVarInt();
        boolean silent = buf.readBoolean();
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_ENTRIES)
            throw new DecoderException("Invalid broadcast console BGM count: " + count);
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String token = buf.readUtf(256);
            int volumePercent = buf.readVarInt();
            boolean entryEnabled = buf.readBoolean();
            entries.add(new Entry(token, volumePercent, entryEnabled));
        }
        return new BroadcastConsoleBgmPacket(pos, enabled, mode, duckPercent, silent, entries);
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

    public static void handle(BroadcastConsoleBgmPacket packet, IPayloadContext context) {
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

            List<BroadcastHostProfileManager.BgmEntry> sanitized = new ArrayList<>();
            List<String> seen = new ArrayList<>();
            for (Entry entry : packet.entries()) {
                String token = entry.token() == null ? "" : entry.token().trim();
                if (token.isEmpty() || seen.contains(token))
                    continue;
                seen.add(token);
                BroadcastHostProfileManager.BgmEntry copy = new BroadcastHostProfileManager.BgmEntry();
                copy.token = token;
                copy.volumePercent = BroadcastHostProfileManager.clampBgmVolumePercent(entry.volumePercent());
                copy.enabled = entry.enabled();
                sanitized.add(copy);
                if (sanitized.size() >= MAX_ENTRIES)
                    break;
            }

            BroadcastHostProfileManager.INSTANCE.saveBgmSettings(stationId, packet.enabled(),
                packet.mode(), packet.duckPercent(), sanitized);
            // 播放/暂停等即时操作只应用配置，不重开界面、不弹出“已保存”提示，保证像播放器一样即时响应。
            if (packet.silent())
                return;
            BroadcastConsoleBlock.sendOpen(player, packet.consolePos());
            UiToastPacket.show(player, Component.translatable("create_stationbroadcast.toast.bgm_saved"), false);
        });
    }
}
