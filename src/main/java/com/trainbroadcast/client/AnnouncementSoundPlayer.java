package com.trainbroadcast.client;

import java.util.List;
import java.util.Map;

import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Client-side entry point for a broadcast. Delegates to
 * {@link AnnouncementSequencer}, which keeps one sound source per speaker
 * (so walking between speaker areas is handled by plain distance attenuation).
 */
@OnlyIn(Dist.CLIENT)
public class AnnouncementSoundPlayer {

    public static void play(long session, BlockPos speakerPos, List<String> tokens, String title, String station,
                            Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                            float volume, float pitch, int priority,
                            boolean positional, double x, double y, double z, float elapsedSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null)
            return;
        AnnouncementSequencer.play(session, speakerPos, tokens, title, station, audioSources, volume, pitch,
            priority, positional, x, y, z, elapsedSeconds);
    }

    /** 播放中调整某只音箱的音量。 */
    public static void updateVolume(long session, BlockPos speakerPos, float volume) {
        AnnouncementSequencer.updateVolume(session, speakerPos, volume);
    }

    /** 停止指定音箱上的播报；{@code speakerPos} 为 {@link BlockPos#ZERO} 时停整场。 */
    public static void stopSession(long session, BlockPos speakerPos) {
        AnnouncementSequencer.stopSession(session, speakerPos);
    }
}
