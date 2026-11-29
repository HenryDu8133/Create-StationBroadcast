package com.trainbroadcast.announcement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class AudioTemplatePresets {

    private static final Pattern PLATFORM_JA = Pattern.compile("ja-\\d+");
    private static final Pattern PLATFORM_CH = Pattern.compile("ch-\\d+");
    private static final Pattern DESTINATION_JA = Pattern.compile("ja-[\\p{L}\\p{N}]{2,32}", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESTINATION_CH = Pattern.compile("ch-[\\p{L}\\p{N}]{2,32}", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINE_JA = Pattern.compile("ja-[a-z]{1,4}", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINE_CH = Pattern.compile("ch-[a-z]{1,4}", Pattern.CASE_INSENSITIVE);
    private static final Pattern DELAY_MIN_JA = Pattern.compile("ja-\\d+min", Pattern.CASE_INSENSITIVE);
    private static final Pattern DELAY_MIN_CH = Pattern.compile("ch-\\d+", Pattern.CASE_INSENSITIVE);
    private static final Set<String> FIXED_CLIPS = Set.of(
        "ksts", "fc1", "fc2", "fc3", "fc4", "jz1", "jz2", "jz3", "jz4", "clc",
        "zt", "to", "nextsta", "warn", "doorwarn",
        "delay1", "delay2", "delay3", "delay4", "cancel1", "cancel2");
    private static final Set<String> DELAY_REASONS = Set.of(
        "default_delay", "delaytrain", "prev", "prio", "signal", "track", "staff", "ops", "special", "oos",
        "stalled", "extended_stop", "derailed");

    private AudioTemplatePresets() {}

    public static String build(AnnouncementType type, List<String> availableTokens) {
        Set<String> available = availableTokens.stream()
            .map(token -> token.toLowerCase(Locale.ROOT))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<String> out = new ArrayList<>();

        switch (type) {
            case APPROACHING -> {
                addIfPresent(out, available, "ksts");
                addApproachingLanguage(out, available, "ja", PLATFORM_JA, DESTINATION_JA, LINE_JA);
                addApproachingLanguage(out, available, "ch", PLATFORM_CH, DESTINATION_CH, LINE_CH);
            }
            case ARRIVAL -> {
                addIfPresent(out, available, "ksts");
                addArrivalLanguage(out, available, "ja", PLATFORM_JA, LINE_JA, DESTINATION_JA, true);
                addArrivalLanguage(out, available, "ch", PLATFORM_CH, LINE_CH, DESTINATION_CH, true);
            }
            case ARRIVAL_TERMINAL -> {
                addIfPresent(out, available, "ksts");
                addArrivalLanguage(out, available, "ja", PLATFORM_JA, LINE_JA, DESTINATION_JA, false);
                addArrivalLanguage(out, available, "ch", PLATFORM_CH, LINE_CH, DESTINATION_CH, false);
            }
            case DEPARTURE -> {
                addIfPresent(out, available, "fc1");
                addIfPresent(out, available, "ja-doorwarn");
                addIfPresent(out, available, "ch-doorwarn");
                addDepartureLanguage(out, available, "ja", PLATFORM_JA, DESTINATION_JA);
                addDepartureLanguage(out, available, "ch", PLATFORM_CH, DESTINATION_CH);
            }
            case DELAY_SIGNAL, SIGNAL_WAIT -> {
                addIfPresent(out, available, "ksts");
                addDelayLanguage(out, available, "ja", LINE_JA, DELAY_MIN_JA);
                addDelayLanguage(out, available, "ch", LINE_CH, DELAY_MIN_CH);
            }
            case CANCELLED -> {
                addIfPresent(out, available, "ksts");
                addCancelLanguage(out, available, "ja", LINE_JA);
                addCancelLanguage(out, available, "ch", LINE_CH);
            }
            case DOOR_CLOSE -> addIfPresent(out, available, "doorwarn");
            default -> {
                return "";
            }
        }
        return String.join(" ", out);
    }

    private static void addApproachingLanguage(List<String> out, Set<String> available, String lang,
                                                Pattern platform, Pattern destination, Pattern line) {
        addIfPresent(out, available, lang + "-jz1");
        if ("ch".equals(lang)) {
            addDynamicIfAvailable(out, available, lang + "-{terminal}", destination);
            addIfPresent(out, available, lang + "-jz2");
            addLineIfAvailable(out, available, lang, line);
            addTrainName(out, available, lang);
            addIfPresent(out, available, lang + "-jz3");
            addDynamicIfAvailable(out, available, lang + "-{platform}", platform);
        } else {
            addDynamicIfAvailable(out, available, lang + "-{platform}", platform);
            addIfPresent(out, available, lang + "-jz2");
            addDynamicIfAvailable(out, available, lang + "-{terminal}", destination);
            addIfPresent(out, available, lang + "-jz3");
            addLineIfAvailable(out, available, lang, line);
            addTrainName(out, available, lang);
        }
        addIfPresent(out, available, lang + "-jz4");
    }

    private static void addArrivalLanguage(List<String> out, Set<String> available, String lang,
                                           Pattern platform, Pattern line, Pattern station,
                                           boolean withNext) {
        out.add(lang + "-{train_name}");
        addIfPresent(out, available, lang + "-clc");
        addDynamicIfAvailable(out, available, lang + "-{platform}", platform);
        addIfPresent(out, available, lang + "-zt");
        addLineIfAvailable(out, available, lang, line);
        if ("ch".equals(lang)) {
            addIfPresent(out, available, lang + "-to");
            addDynamicIfAvailable(out, available, lang + "-{terminal}", station);
            if (withNext) {
                addIfPresent(out, available, lang + "-nextsta");
                addDynamicIfAvailable(out, available, lang + "-{next_station}", station);
            }
        } else {
            addDynamicIfAvailable(out, available, lang + "-{terminal}", station);
            if (withNext) {
                addIfPresent(out, available, lang + "-to");
                addIfPresent(out, available, lang + "-nextsta");
                addDynamicIfAvailable(out, available, lang + "-{next_station}", station);
            }
        }
        addIfPresent(out, available, lang + "-warn");
    }

    private static void addDepartureLanguage(List<String> out, Set<String> available, String lang,
                                             Pattern platform, Pattern destination) {
        addIfPresent(out, available, lang + "-fc1");
        addDynamicIfAvailable(out, available, lang + "-{platform}", platform);
        addIfPresent(out, available, lang + "-fc2");
        if ("ch".equals(lang)) {
            addIfPresent(out, available, lang + "-fc3");
            addDynamicIfAvailable(out, available, lang + "-{terminal}", destination);
            addIfPresent(out, available, lang + "-nextsta");
            addDynamicIfAvailable(out, available, lang + "-{next_station}", destination);
        } else {
            addDynamicIfAvailable(out, available, lang + "-{terminal}", destination);
            addIfPresent(out, available, lang + "-fc3");
            addIfPresent(out, available, lang + "-nextsta");
            addDynamicIfAvailable(out, available, lang + "-{next_station}", destination);
        }
    }

    private static void addDelayLanguage(List<String> out, Set<String> available, String lang,
                                         Pattern line, Pattern minutes) {
        addIfPresent(out, available, lang + "-delay1");
        addTrainName(out, available, lang);
        addLineIfAvailable(out, available, lang, line);
        if ("ch".equals(lang)) {
            addIfPresent(out, available, lang + "-delay2");
            addDynamicIfAvailable(out, available, lang + "-{delay_reason}",
                Pattern.compile(lang + "-(default_delay|delaytrain|prev|prio|signal|track|staff|ops|special|oos|stalled|extended_stop|derailed)",
                    Pattern.CASE_INSENSITIVE));
            addIfPresent(out, available, lang + "-delay3");
            addDynamicIfAvailable(out, available, lang + "-{delay_minutes}", minutes);
            addIfPresent(out, available, lang + "-delay4");
        } else {
            addDynamicIfAvailable(out, available, lang + "-{delay_reason}",
                Pattern.compile(lang + "-(default_delay|delaytrain|prev|prio|signal|track|staff|ops|special|oos|stalled|extended_stop|derailed)",
                    Pattern.CASE_INSENSITIVE));
            addIfPresent(out, available, lang + "-delay2");
            addDynamicIfAvailable(out, available, lang + "-{delay_minutes}min", minutes);
            addIfPresent(out, available, lang + "-delay3");
        }
    }

    private static void addCancelLanguage(List<String> out, Set<String> available, String lang, Pattern line) {
        addIfPresent(out, available, lang + "-cancel1");
        addLineIfAvailable(out, available, lang, line);
        addTrainName(out, available, lang);
        addIfPresent(out, available, lang + "-cancel2");
    }

    private static void addTrainName(List<String> out, Set<String> available, String lang) {
        out.add(lang + "-{train_name}");
        addIfPresent(out, available, lang + "-clc");
    }

    private static void addIfPresent(List<String> out, Set<String> available, String token) {
        if (available.contains(token.toLowerCase(Locale.ROOT)))
            out.add(token);
    }

    private static void addDynamicIfAvailable(List<String> out, Set<String> available,
                                              String templateToken, Pattern candidatePattern) {
        if (available.stream().anyMatch(token ->
                candidatePattern.matcher(token).matches() && !isFixedClip(token)))
            out.add(templateToken);
    }

    private static void addLineIfAvailable(List<String> out, Set<String> available,
                                           String lang, Pattern candidatePattern) {
        boolean exists = available.stream().anyMatch(token -> {
            if (!candidatePattern.matcher(token).matches() || isFixedClip(token))
                return false;
            String suffix = token.substring(lang.length() + 1).toLowerCase(Locale.ROOT);
            return !DELAY_REASONS.contains(suffix);
        });
        if (exists)
            out.add(lang + "-{line}");
    }

    private static boolean isFixedClip(String token) {
        String value = token.toLowerCase(Locale.ROOT);
        int separator = value.indexOf('-');
        if (separator >= 0)
            value = value.substring(separator + 1);
        return FIXED_CLIPS.contains(value);
    }
}
