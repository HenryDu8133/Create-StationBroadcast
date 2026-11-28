package com.trainbroadcast.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Client-side hooks driving the announcement sequencer: advance the token queue
 * once per client tick, and drop any in-flight broadcast when leaving a world so
 * stale clips do not survive a disconnect.
 */
@OnlyIn(Dist.CLIENT)
public class AnnouncementClientEvents {

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        // 音频目录扫描/过期刷新放到后台线程，主线程只读快照
        AudioManager.maintain();
        AnnouncementSequencer.tick();
    }

    @SubscribeEvent
    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        AnnouncementSequencer.stop();
    }
}
