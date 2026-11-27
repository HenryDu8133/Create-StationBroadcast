package com.trainbroadcast.client;

import java.util.List;
import java.util.Map;

import com.trainbroadcast.network.PlayAnnouncementPacket;

import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Client-side entry point for a broadcast. Delegates to
 * {@link AnnouncementSequencer}, which resolves each token to a local or
 * remote clip and streams it through the vanilla sound engine in order.
 */
@OnlyIn(Dist.CLIENT)
public class AnnouncementSoundPlayer {

    public static void play(long session, List<String> tokens, String title, String station,
                            Map<String, PlayAnnouncementPacket.AudioSource> audioSources,
                            float volume, float pitch, int priority,
                            boolean positional, double x, double y, double z, float elapsedSeconds) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null)
            return;
        AnnouncementSequencer.play(session, tokens, title, station, audioSources, volume, pitch, priority,
            positional, x, y, z, elapsedSeconds);
    }

    /** 播放中音量调整，实时同步到当前音频块。 */
    public static void updateVolume(long session, float volume) {
        AnnouncementSequencer.updateVolume(session, volume);
    }

    /** 离开收听范围时停止本场播报，重新进入时再按进度续播。 */
    public static void stopSession(long session) {
        AnnouncementSequencer.stopSession(session);
    }
}
