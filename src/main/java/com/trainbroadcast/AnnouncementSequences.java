package com.trainbroadcast;

import java.util.ArrayList;
import java.util.List;

public final class AnnouncementSequences {

    private AnnouncementSequences() {
    }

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

    public static List<String> doorClose() {
        return List.of("doorwarn");
    }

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

    public static List<String> cancelled(String trainName, String lineName) {
        List<String> seq = new ArrayList<>();
        seq.add("ksts");
        seq.add("ja-cancel1");
        seq.add("ja-" + lineName);
        addTrainName(seq, "ja-", trainName);
        seq.add("ja-cancel2");
        seq.add("ch-cancel1");
        seq.add("ch-" + lineName);
        addTrainName(seq, "ch-", trainName);
        seq.add("ch-cancel2");
        return seq;
    }

    private static void addTrainName(List<String> seq, String langPrefix, String trainName) {
        if (trainName == null || trainName.isBlank())
            return;
        seq.add(langPrefix + trainName.trim());
        seq.add(langPrefix + "clc");
    }
}
