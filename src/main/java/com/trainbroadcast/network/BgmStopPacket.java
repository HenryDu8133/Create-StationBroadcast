package com.trainbroadcast.network;

import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.client.BgmController;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 服务端通知客户端停止大厅背景音乐（离开范围 / 关闭 BGM / 音箱被移除）。 */
public record BgmStopPacket() implements CustomPacketPayload {

    public static final BgmStopPacket INSTANCE = new BgmStopPacket();

    public static final Type<BgmStopPacket> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(TrainBroadcast.MODID, "bgm_stop"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BgmStopPacket> STREAM_CODEC =
        StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(BgmStopPacket packet, IPayloadContext context) {
        context.enqueueWork(BgmController::stop);
    }
}
