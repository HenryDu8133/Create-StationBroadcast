package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.List;

import com.trainbroadcast.TrainBroadcast;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 服务端 -> 客户端：当前正在播放的音箱位置列表。 */
public record BroadcastHostSpeakerStatusPacket(List<BlockPos> playingPositions)
        implements CustomPacketPayload {

    private static final int MAX_ENTRIES = 4096;

    public static final Type<BroadcastHostSpeakerStatusPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "host_speaker_status"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostSpeakerStatusPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.playingPositions().size());
                for (BlockPos pos : packet.playingPositions())
                    buf.writeBlockPos(pos);
            },
            buf -> {
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_ENTRIES)
                    throw new DecoderException("Invalid speaker status count: " + count);
                List<BlockPos> positions = new ArrayList<>(count);
                for (int i = 0; i < count; i++)
                    positions.add(buf.readBlockPos());
                return new BroadcastHostSpeakerStatusPacket(positions);
            });

    public BroadcastHostSpeakerStatusPacket {
        playingPositions = List.copyOf(playingPositions);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostSpeakerStatusPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveSpeakerStatus(packet));
    }
}
