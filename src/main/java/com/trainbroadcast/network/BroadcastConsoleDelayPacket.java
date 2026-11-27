package com.trainbroadcast.network;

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
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 客户端 -> 服务端：从控制台发起一次晚点广播。
 *
 * <p>车次、线路、站台、原因和分钟数会填入 delay_signal 模板的占位符，
 * 音频 token 由模板引擎解析后推送到本站全部音箱。
 */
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
                UiToastPacket.show(operator, "本站没有匹配的音箱站点，无法广播", true);
                return;
            }

            String reason = packet.reason() == null || packet.reason().isBlank()
                ? "default_delay" : packet.reason().trim();
            String displayLine = packet.line() == null ? "" : packet.line().trim();
            String lineCode = com.trainbroadcast.StationDirectory.lineCodeForName(displayLine);
            if (lineCode.isEmpty())
                lineCode = displayLine;
            int minutes = Math.max(1, Math.min(99, packet.minutes()));
            String train = packet.train() == null ? "" : packet.train().trim();
            AnnouncementContext ctx = AnnouncementContext.builder()
                .trainName(train)
                .line(lineCode)
                .platform(packet.platform() == null ? "" : packet.platform().trim())
                .delayReason(reason)
                .delayMinutes(minutes)
                .build();

            List<String> tokens = TemplateManager.INSTANCE.buildManualTokens(
                covered.get(0), AnnouncementType.DELAY_SIGNAL, ctx);
            if (tokens.isEmpty()) {
                UiToastPacket.show(operator, "晚点模板为空，无法广播", true);
                return;
            }

            String title = "晚点广播 " + (train.isEmpty() ? "" : train + " ")
                + (ctx.get("line").isEmpty() ? "" : ctx.get("line") + " ")
                + (ctx.get("platform").isEmpty() ? "" : ctx.get("platform") + " 站台 ")
                + minutes + " 分";
            int speakers = ConsoleAnnouncementDispatcher.play(operator, covered, tokens, title, 1, false);
            UiToastPacket.show(operator,
                speakers > 0 ? "已向 " + speakers + " 个音箱发送晚点广播" : "没有可用音箱", speakers <= 0);
        });
    }
}
