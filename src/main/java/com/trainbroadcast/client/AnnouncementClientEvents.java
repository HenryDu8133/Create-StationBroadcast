package com.trainbroadcast.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@OnlyIn(Dist.CLIENT)
public class AnnouncementClientEvents {

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        AudioManager.maintain();
        AnnouncementSequencer.tick();
        BgmController.tick();
    }

    @SubscribeEvent
    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        AnnouncementSequencer.stop();
        BgmController.stop();
    }
}
