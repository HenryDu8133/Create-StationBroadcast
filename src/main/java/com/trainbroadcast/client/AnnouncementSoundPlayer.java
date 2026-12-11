package com.trainbroadcast.client;

import java.util.List;
import java.util.Map;

import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public class AnnouncementSoundPlayer {

    public static void play(long session, BlockPos speakerPos, List<String> tokens, String title, String station,
                            Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                            float volume, float pitch, int priority,
                            boolean positional, double x, double y, double z, float elapsedSeconds,
                            float rangeRadius) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null)
            return;
        AnnouncementSequencer.play(session, speakerPos, tokens, title, station, audioSources, volume, pitch,
            priority, positional, x, y, z, elapsedSeconds, rangeRadius);
    }

    public static void updateVolume(long session, BlockPos speakerPos, float volume) {
        AnnouncementSequencer.updateVolume(session, speakerPos, volume);
    }

    public static void stopSession(long session, BlockPos speakerPos) {
        AnnouncementSequencer.stopSession(session, speakerPos);
    }
}
