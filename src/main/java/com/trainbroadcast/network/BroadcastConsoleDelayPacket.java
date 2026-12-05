package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.ConsoleAnnouncementDispatcher;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.announcement.AnnouncementContext;
import com.trainbroadcast.announcement.AnnouncementType;
import com.trainbroadcast.announcement.TemplateManager;
import com.trainbroadcast.block.BroadcastConsoleBlock;
import com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastConsoleDelayPacket(BlockPos consolePos, String line, String platform,
                                          String train, String reason, int minutes)
        implements CustomPacketPayload {

    public static final Type<BroadcastConsoleDelayPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_console_delay"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastConsoleDelayPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.consolePos());
                buf.writeUtf(safe(packet.line(), 64), 64);
                buf.writeUtf(safe(packet.platform(), 32), 32);
                buf.writeUtf(safe(packet.train(), 128), 128);
                buf.writeUtf(safe(packet.reason(), 64), 64);
                buf.writeVarInt(Math.max(0, Math.min(999, packet.minutes())));
            },
            buf -> new BroadcastConsoleDelayPacket(buf.readBlockPos(), buf.readUtf(64), buf.readUtf(32),
                buf.readUtf(128), buf.readUtf(64), buf.readVarInt()));

    private static String safe(String value, int max) {
        if (value == null)
            return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastConsoleDelayPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer operator))
                return;
            if (!BroadcastHostPacketSupport.canUseHost(operator, packet.consolePos()))
                return;
            if (!(operator.level().getBlockEntity(packet.consolePos())
                    instanceof BroadcastConsoleBlockEntity console))
                return;
            String stationId = console.getStationId();
            if (stationId == null || stationId.isBlank())
                return;

            List<String> covered = BroadcastConsoleBlock.coveredStations(operator.server, stationId);
            if (covered.isEmpty()) {
                UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.no_matching_speakers"), true);
                return;
            }

            String platform = packet.platform() == null ? "" : packet.platform().trim();
            List<String> targets = new ArrayList<>(covered.size());
            for (String station : covered) {
                if (platform.isEmpty()
                        || platform.equals(com.trainbroadcast.StationDirectory.platformFor(station)))
                    targets.add(station);
            }
            if (targets.isEmpty()) {
                UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.platform_no_matching_speakers"), true);
                return;
            }

            String reason = com.trainbroadcast.announcement.RemoteAudioIndexManager
                .resolveDelayReason(packet.reason());
            String displayLine = packet.line() == null ? "" : packet.line().trim();
            String lineCode = com.trainbroadcast.StationDirectory.lineCodeForName(displayLine);
            if (lineCode.isEmpty())
                lineCode = displayLine;
            int minutes = Math.max(1, Math.min(99, packet.minutes()));
            String train = packet.train() == null ? "" : packet.train().trim();
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(train)
                .line(lineCode)
                .platform(platform)
                .delayReason(reason)
                .delayMinutes(minutes)
                .build();

            List<String> tokens = TemplateManager.INSTANCE.buildManualTokens(
                targets.get(0), AnnouncementType.DELAY_SIGNAL, ctx);
            if (tokens.isEmpty()) {
                UiToastPacket.show(operator, Component.translatable("create_stationbroadcast.toast.delay_template_empty"), true);
                return;
            }

            String platformWord = Component.translatable("create_stationbroadcast.toast.platform_word").getString();
            String title = Component.translatable("create_stationbroadcast.toast.title_delay",
                train.isEmpty() ? "" : train + " ",
                ctx.get("line").isEmpty() ? "" : ctx.get("line") + " ",
                ctx.get("platform").isEmpty() ? "" : ctx.get("platform") + " " + platformWord + " ",
                minutes).getString();
            int speakers = ConsoleAnnouncementDispatcher.play(operator, targets, tokens, title, 1, false);
            UiToastPacket.show(operator,
                speakers > 0
                    ? Component.translatable("create_stationbroadcast.toast.delay_sent", speakers)
                    : Component.translatable("create_stationbroadcast.toast.no_speakers"),
                speakers <= 0);
        });
    }
}
