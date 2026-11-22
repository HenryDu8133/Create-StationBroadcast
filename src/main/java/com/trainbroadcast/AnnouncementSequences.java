package com.trainbroadcast;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the ordered audio-token sequences for each broadcast type, following
 * AUDIO_TOKEN_ORDER.md. Station names are used directly (per user preference),
 * so a station named "中央駅" maps to tokens {@code ch-中央駅} / {@code ja-中央駅}.
 */
public final class AnnouncementSequences {

    private AnnouncementSequences() {
    }

    /** 进站预告 (doc 3.1)：ksts + 日文/中文两轨，车次放在线路后面。 */
    public static List<String> approaching(String platform, String terminal, String lineName,
                                           String trainName) {
        List<String> seq = new ArrayList<>();
        seq.add("ksts");
        seq.add("ja-jz1");
        seq.add("ja-" + platform);
        seq.add("ja-jz2");
        seq.add("ja-" + terminal);
        seq.add("ja-jz3");
        seq.add("ja-" + lineName);
        addTrainName(seq, "ja-", trainName);
        seq.add("ja-jz4");
        seq.add("ch-jz1");
        seq.add("ch-" + terminal);
        seq.add("ch-jz2");
        seq.add("ch-" + lineName);
        addTrainName(seq, "ch-", trainName);
        seq.add("ch-jz3");
        seq.add("ch-" + platform);
        seq.add("ch-jz4");
        return seq;
    }

    /** 关门提醒：门铃是现成的整段音频 doorwarn.wav，直接播放。 */
    public static List<String> doorClose() {
        return List.of("doorwarn");
    }

    /** 到达[非终点站] (doc 3.4 branch 1, platform/line omitted). */
    public static List<String> arrival(String trainName, String destName, String nextName) {
        List<String> seq = new ArrayList<>();
        seq.add("ksts");
        addTrainName(seq, "ja-", trainName);
        seq.add("ja-" + destName);
        seq.add("ja-to");
        seq.add("ja-nextsta");
        seq.add("ja-" + nextName);
        seq.add("ja-warn");
        addTrainName(seq, "ch-", trainName);
        seq.add("ch-" + destName);
        seq.add("ch-to");
        seq.add("ch-nextsta");
        seq.add("ch-" + nextName);
        seq.add("ch-warn");
        return seq;
    }

    /** 到达[终点站] (doc 3.4 branch 2). */
    public static List<String> arrivalTerminal(String trainName, String destName) {
        List<String> seq = new ArrayList<>();
        seq.add("ksts");
        addTrainName(seq, "ja-", trainName);
        seq.add("ja-" + destName);
        seq.add("ja-warn");
        addTrainName(seq, "ch-", trainName);
        seq.add("ch-" + destName);
        seq.add("ch-to");
        seq.add("ch-warn");
        return seq;
    }

    /** 发车提醒 (doc 3.5 branch 1). */
    public static List<String> departure(String destName, String nextName) {
        List<String> seq = new ArrayList<>();
        seq.add("fc1");
        seq.add("ja-doorwarn");
        seq.add("ch-doorwarn");
        seq.add("ja-fc1");
        seq.add("ja-fc2");
        seq.add("ja-" + destName);
        seq.add("ja-fc3");
        seq.add("ja-nextsta");
        seq.add("ja-" + nextName);
        seq.add("ch-fc1");
        seq.add("ch-fc2");
        seq.add("ch-fc3");
        seq.add("ch-" + destName);
        seq.add("ch-nextsta");
        seq.add("ch-" + nextName);
        return seq;
    }

    /** 延误通知 (doc 3.2). */
    public static List<String> delayed(String trainName, String lineName, String reason, int minutes) {
        List<String> seq = new ArrayList<>();
        seq.add("ksts");
        seq.add("ja-delay1");
        addTrainName(seq, "ja-", trainName);
        seq.add("ja-" + lineName);
        seq.add("ja-" + reason);
        seq.add("ja-delay2");
        seq.add("ja-" + minutes + "min");
        seq.add("ja-delay3");
        seq.add("ch-delay1");
        addTrainName(seq, "ch-", trainName);
        seq.add("ch-" + lineName);
        seq.add("ch-delay2");
        seq.add("ch-" + reason);
        seq.add("ch-delay3");
        seq.add("ch-" + minutes);
        seq.add("ch-delay4");
        return seq;
    }

    /** 车次名音频（ch-<车次> / ja-<车次>），后接“本次列车”提示音 clc；车次名为空时跳过。 */
    private static void addTrainName(List<String> seq, String langPrefix, String trainName) {
        if (trainName == null || trainName.isBlank())
            return;
        seq.add(langPrefix + trainName.trim());
        seq.add(langPrefix + "clc");
    }
}
