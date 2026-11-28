package com.trainbroadcast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import com.trainbroadcast.block.SpeakerBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/**
 * 音箱区域合并。
 *
 * <p>相距不超过 {@link TrainBroadcastConfig#SPEAKER_MERGE_DISTANCE} 的两只音箱视为
 * 同一区域：同一场播报在同一个区域里只从其中一只出声，避免重叠区域听到两份相同
 * 音频（更响、甚至轻微回声）。配置为 0 时不合并，保持“每只音箱一个独立声源”。
 *
 * <p>不同 session（例如两个站点各自在播）即使靠得很近也不会合并。
 */
public final class SpeakerZones {

    /**
     * 从玩家能听到的音箱里挑出实际出声的代表。
     *
     * <p>先保留已经在播放的音箱（{@code keep}），再按离玩家由近到远补充其他音箱；
     * 与已选代表相距不超过合并距离、且是同一场播报的音箱会被跳过。
     *
     * @param player  收听者
     * @param audible 玩家可听范围内的音箱
     * @param keep    本客户端已经在收听、不应因为合并而被换掉的音箱坐标
     * @return 应该出声的音箱（保留的在前，其余按距离由近到远）
     */
    public static List<SpeakerBlockEntity> representatives(ServerPlayer player,
                                                          List<SpeakerBlockEntity> audible,
                                                          Set<BlockPos> keep) {
        List<SpeakerBlockEntity> sorted = new ArrayList<>(audible);
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        sorted.sort(Comparator.comparingDouble(speaker -> speaker.distanceSq(px, py, pz)));

        double mergeDistance = TrainBroadcastConfig.SPEAKER_MERGE_DISTANCE.get();
        double mergeSq = mergeDistance * mergeDistance;
        boolean merge = mergeDistance > 0.0 && sorted.size() > 1;

        List<SpeakerBlockEntity> picked = new ArrayList<>(sorted.size());
        for (SpeakerBlockEntity speaker : sorted) {
            if (keep.contains(speaker.getBlockPos()))
                picked.add(speaker);
        }
        for (SpeakerBlockEntity speaker : sorted) {
            if (keep.contains(speaker.getBlockPos()))
                continue;
            if (merge && mergedWith(picked, speaker, mergeSq))
                continue;
            picked.add(speaker);
        }
        return picked;
    }

    private static boolean mergedWith(List<SpeakerBlockEntity> picked, SpeakerBlockEntity candidate,
                                      double mergeSq) {
        BlockPos pos = candidate.getBlockPos();
        for (SpeakerBlockEntity other : picked) {
            if (other.getActiveSession() != candidate.getActiveSession())
                continue;
            if (distSq(other.getBlockPos(), pos) <= mergeSq)
                return true;
        }
        return false;
    }

    private static double distSq(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private SpeakerZones() {
    }
}
