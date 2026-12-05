package com.trainbroadcast.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.trainbroadcast.TrainBroadcast;

import io.netty.handler.codec.DecoderException;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record BroadcastHostAudioIndexDataPacket(BlockPos hostPos, boolean success, String sourceUrl,
                                                String version, Map<String, List<String>> categorizedTokens, Component notice)
        implements CustomPacketPayload {

    private static final int MAX_TOKENS = 8_192;
    private static final int MAX_CATEGORIES = 128;

    public static final Type<BroadcastHostAudioIndexDataPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "broadcast_host_audio_index_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BroadcastHostAudioIndexDataPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.hostPos());
                buf.writeBoolean(packet.success());
                buf.writeUtf(packet.sourceUrl(), 512);
                buf.writeUtf(packet.version(), 128);

                buf.writeVarInt(packet.categorizedTokens().size());
                for (Map.Entry<String, List<String>> entry : packet.categorizedTokens().entrySet()) {
                    buf.writeUtf(entry.getKey(), 64);
                    buf.writeVarInt(entry.getValue().size());
                    for (String token : entry.getValue()) {
                        buf.writeUtf(token, 256);
                    }
                }

                ComponentSerialization.STREAM_CODEC.encode(buf, packet.notice());
            },
            buf -> {
                BlockPos pos = buf.readBlockPos();
                boolean success = buf.readBoolean();
                String url = buf.readUtf(512);
                String version = buf.readUtf(128);

                int catCount = buf.readVarInt();
                if (catCount < 0 || catCount > MAX_CATEGORIES)
                    throw new DecoderException("Invalid remote audio-index category count: " + catCount);

                Map<String, List<String>> categorizedTokens = new LinkedHashMap<>();
                int totalTokens = 0;
                for (int c = 0; c < catCount; c++) {
                    String catName = buf.readUtf(64);
                    int tokenCount = buf.readVarInt();
                    if (tokenCount < 0 || totalTokens + tokenCount > MAX_TOKENS)
                        throw new DecoderException("Invalid remote audio-index token count: " + tokenCount);
                    totalTokens += tokenCount;
                    List<String> tokens = new ArrayList<>(tokenCount);
                    for (int i = 0; i < tokenCount; i++) {
                        tokens.add(buf.readUtf(256));
                    }
                    categorizedTokens.put(catName, tokens);
                }

                return new BroadcastHostAudioIndexDataPacket(
                    pos, success, url, version, categorizedTokens, ComponentSerialization.STREAM_CODEC.decode(buf));
            });

    public BroadcastHostAudioIndexDataPacket {
        categorizedTokens = Map.copyOf(categorizedTokens);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BroadcastHostAudioIndexDataPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> com.trainbroadcast.client.BroadcastHostScreen.receiveAudioIndex(packet));
    }
}
