package com.trainbroadcast;

import com.trainbroadcast.announcement.AnnouncementType;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client/server-common config. Detection thresholds, cooldowns, audio defaults
 * and the live-typesetting (活字印刷术) remote-audio settings live here.
 *
 * <p>Per-event/per-station templates live in the data-driven
 * {@link com.trainbroadcast.announcement.TemplateManager} and its JSON files.
 */
public class TrainBroadcastConfig {

    public static final ModConfigSpec SPEC;

    // ----- Detection thresholds (ticks) -----
    public static final ModConfigSpec.DoubleValue APPROACH_DISTANCE;
    public static final ModConfigSpec.IntValue    APPROACH_ETA_SECONDS;
    public static final ModConfigSpec.DoubleValue ARRIVED_SPEED_THRESHOLD;
    public static final ModConfigSpec.IntValue    SIGNAL_WAIT_TICKS;
    public static final ModConfigSpec.IntValue    SCHEDULE_WAIT_TICKS;
    public static final ModConfigSpec.IntValue    DELAY_WAIT_TICKS;
    public static final ModConfigSpec.IntValue    DELAY_COOLDOWN_TICKS;
    public static final ModConfigSpec.IntValue    EVENT_COOLDOWN_TICKS;

    // ----- Announcement formatting / audio -----
    public static final ModConfigSpec.ConfigValue<String> LANGUAGE;
    public static final ModConfigSpec.ConfigValue<String> APPROACH_SOUND_TEMPLATE;
    public static final ModConfigSpec.ConfigValue<String> ARRIVED_SOUND_TEMPLATE;
    public static final ModConfigSpec.DoubleValue VOLUME;
    public static final ModConfigSpec.DoubleValue PITCH;

    // ----- 活字印刷术 (live-typesetting remote audio) -----
    public static final ModConfigSpec.ConfigValue<String>  AUDIO_REPO_BASE_URL;
    public static final ModConfigSpec.ConfigValue<String>  AUDIO_REPO_BRANCH;
    public static final ModConfigSpec.ConfigValue<String>  AUDIO_FILE_URL_TEMPLATE;
    public static final ModConfigSpec.ConfigValue<String>  AUDIO_CACHE_DIR;
    public static final ModConfigSpec.IntValue             DOWNLOAD_TIMEOUT_SEC;
    public static final ModConfigSpec.IntValue             DOWNLOAD_PARALLELISM;
    public static final ModConfigSpec.BooleanValue         DOWNLOAD_AUTO_PREFETCH;

    // ----- Speaker -----
    public static final ModConfigSpec.IntValue SPEAKER_ACTIVE_TICKS;
    /** 相隔多少格以内的音箱视为同一区域（同场播报只从其中一只出声）；0 = 不合并。 */
    public static final ModConfigSpec.DoubleValue SPEAKER_MERGE_DISTANCE;

    // ----- Audio directory / line -----
    public static final ModConfigSpec.ConfigValue<String> AUDIO_DIR;
    public static final ModConfigSpec.ConfigValue<String> LINE_NAME;

    // ----- Per-event master toggles (global on/off override) -----
    public static final ModConfigSpec.BooleanValue ENABLE_APPROACHING;
    public static final ModConfigSpec.BooleanValue ENABLE_ARRIVAL;
    public static final ModConfigSpec.BooleanValue ENABLE_DEPARTURE;
    public static final ModConfigSpec.BooleanValue ENABLE_DELAY;
    public static final ModConfigSpec.BooleanValue ENABLE_SIGNAL_WAIT;
    public static final ModConfigSpec.BooleanValue ENABLE_SCHEDULE_WAIT;
    public static final ModConfigSpec.BooleanValue ENABLE_SCHEDULE_COMPLETE;
    public static final ModConfigSpec.BooleanValue ENABLE_TRANSIT_STATUS;
    public static final ModConfigSpec.BooleanValue ENABLE_END_OF_TRACKS;
    public static final ModConfigSpec.BooleanValue ENABLE_DERAILMENT;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("detection");
        APPROACH_DISTANCE = b
            .comment("Remaining track distance (in blocks/meters) at which the 'approaching' announcement is triggered.")
            .defineInRange("approachDistance", 48.0, 1.0, 100000.0);
        APPROACH_ETA_SECONDS = b
            .comment("Seconds before arrival at which the 'approaching' announcement fires (uses CRN ETA).",
                     "This is the primary trigger; approachDistance is only used when CRN has no ETA data.")
            .defineInRange("approachEtaSeconds", 45, 1, 3600);
        ARRIVED_SPEED_THRESHOLD = b
            .comment("Train speed below which a train is considered stopped (used to debounce arrival).")
            .defineInRange("arrivedSpeedThreshold", 0.05, 0.0, 1.0);
        SIGNAL_WAIT_TICKS = b
            .comment("How many ticks (20 tps) a train must wait at a signal before the 'signal wait' informational announcement fires. Set 0 to disable.")
            .defineInRange("signalWaitTicks", 200, 0, 72000);
        SCHEDULE_WAIT_TICKS = b
            .comment("How many ticks a train must dwell on a schedule-condition wait before the 'schedule wait' announcement fires. Set 0 to disable.")
            .defineInRange("scheduleWaitTicks", 300, 0, 72000);
        DELAY_WAIT_TICKS = b
            .comment("How many ticks waiting at a signal count as a 'delay' (formal delay announcement). Set 0 to disable.")
            .defineInRange("delayWaitTicks", 600, 0, 72000);
        DELAY_COOLDOWN_TICKS = b
            .comment("Minimum ticks between two delay announcements for the same cause.")
            .defineInRange("delayCooldownTicks", 6000, 0, 72000);
        EVENT_COOLDOWN_TICKS = b
            .comment("Minimum ticks between repeated signal-wait / schedule-wait announcements.")
            .defineInRange("eventCooldownTicks", 3600, 0, 72000);
        b.pop();

        b.push("announcement");
        LANGUAGE = b
            .comment("Language code used by templates via the {lang} placeholder. Examples: 'zh', 'ja', 'en'.")
            .define("language", "zh");
        APPROACH_SOUND_TEMPLATE = b
            .comment("Legacy sound path template (kept for compat). Placeholders: {lang}, {station}.")
            .define("approachSoundTemplate", "{lang}/approach_{station}");
        ARRIVED_SOUND_TEMPLATE = b
            .comment("Legacy sound path template (kept for compat). Placeholders: {lang}, {station}.")
            .define("arrivedSoundTemplate", "{lang}/arrived_{station}");
        VOLUME = b.comment("Default announcement volume (0.0 - 10.0). Per-speaker overrides TBD.").defineInRange("volume", 1.0, 0.0, 10.0);
        PITCH  = b.comment("Default announcement pitch.").defineInRange("pitch", 1.0, 0.5, 2.0);
        b.pop();

        b.push("audioRepo");
        b.comment("=== 活字印刷术 (Live-Typesetting Remote Audio) ===",
                   "Set audioRepoBaseUrl to the root of any static-HTTP host (Gitea raw, GitHub raw, R2/OSS, LAN nginx) that",
                   "stores one WAV per token. The client downloads missing tokens in the background (never blocking playback)",
                   "and caches them under audioCacheDir so restarting the game keeps them. Set baseUrl to '' to disable.");
        AUDIO_REPO_BASE_URL = b
            .comment("Base URL of the audio repo. Examples:\n" +
                     "  Gitea:        https://gitea.example.com/acme/audio-zh/raw\n" +
                     "  GitHub raw:   https://raw.githubusercontent.com/acme/audio-pack\n" +
                     "  Cloudflare R2: https://audio.example.com (no bucket path in base)\n" +
                     "  Local LAN:    http://192.168.1.100:8080/audio")
            .define("audioRepoBaseUrl", "");
        AUDIO_REPO_BRANCH = b
            .comment("Branch / sub-path segment inserted via {branch} in the URL template below.")
            .define("audioRepoBranch", "main");
        AUDIO_FILE_URL_TEMPLATE = b
            .comment("URL template per token. Supported placeholders: {base} {branch} {lang} {category} {token} {ext}.\n" +
                     "  {category} is auto-inferred from the token name and matches one of:\n" +
                     "     Music  – music-/bgm-/ost-/jingle- prefix\n" +
                     "     Voice  – zh-/ja-/en-/other spoken fragments (default)\n" +
                     "     Beep   – ksts, fc*, door*, bell*, chime*, ding*\n" +
                     "     Station– tokens with CJK kanji (typical station names)\n" +
                     "  Default (upload the 4 folders Music/Voice/Beep/Station directly):\n" +
                     "        {base}/{branch}/{category}/{token}.{ext}\n" +
                     "  Flat bucket (no branch):  {base}/{category}/{token}.{ext}\n" +
                     "  Per-language packs:       {base}/{branch}/{lang}/{category}/{token}.{ext}")
            .define("audioFileUrlTemplate", "{base}/{branch}/{category}/{token}.{ext}");
        AUDIO_CACHE_DIR = b
            .comment("Local folder (relative to the run dir) where downloaded tokens are cached permanently.")
            .define("audioCacheDir", "config/trainbroadcast/cache/audio");
        DOWNLOAD_TIMEOUT_SEC = b
            .comment("HTTP connect/read timeout in seconds per token download.")
            .defineInRange("downloadTimeoutSec", 15, 1, 300);
        DOWNLOAD_PARALLELISM = b
            .comment("Max concurrent downloads. 2 is usually enough; raise to 4-8 on very fast connections.")
            .defineInRange("downloadParallelism", 2, 1, 16);
        DOWNLOAD_AUTO_PREFETCH = b
            .comment("Scan referenced tokens from station JSONs at startup and prefetch anything missing in the background.")
            .define("downloadAutoPrefetch", true);
        b.pop();

        b.push("speaker");
        SPEAKER_ACTIVE_TICKS = b
            .comment("How many ticks the speaker LED stays red after an announcement.")
            .defineInRange("activeTicks", 60, 10, 400);
        SPEAKER_MERGE_DISTANCE = b
            .comment("相隔不超过该距离（格）的音箱视为同一区域，同场播报只从其中一只出声，\n" +
                     "避免重叠区域出现两份相同音频（更响/轻微回声）。0 = 不合并。")
            .defineInRange("mergeDistance", 8.0, 0.0, 64.0);
        b.pop();

        b.push("audio");
        AUDIO_DIR = b
            .comment("Root directory of local announcement audio. Scanned sub-dirs:\n" +
                     "    custom/               player override (highest priority)\n" +
                     "    cache/                HTTP cache (managed automatically)\n" +
                     "    Music/ Voice/ Beep/ Station/   pack defaults (Music lowest, Station highest within pack)")
            .define("audioDir", "config/trainbroadcast/audio");
        LINE_NAME = b
            .comment("Optional line name used via the {line} placeholder. Leave empty to skip line announcements.")
            .define("lineName", "");
        b.pop();

        b.push("events");
        b.comment("Global on/off toggles for each announcement event type.");
        ENABLE_APPROACHING      = b.define("approaching",      true);
        ENABLE_ARRIVAL          = b.define("arrival",          true);
        ENABLE_DEPARTURE        = b.define("departure",        true);
        ENABLE_DELAY            = b.define("delay_signal",     true);
        ENABLE_SIGNAL_WAIT      = b.define("signal_wait",      true);
        ENABLE_SCHEDULE_WAIT    = b.define("schedule_wait",    true);
        ENABLE_SCHEDULE_COMPLETE= b.define("schedule_complete",true);
        ENABLE_TRANSIT_STATUS   = b.define("transit_status",   true);
        ENABLE_END_OF_TRACKS    = b.define("end_of_tracks",    true);
        ENABLE_DERAILMENT       = b.define("derailment",       true);
        b.pop();

        SPEC = b.build();
    }

    private TrainBroadcastConfig() {}

    /**
     * Master enablement check: combines the per-event config toggles with the
     * template-manager per-station override so stations can disable an event
     * even when the global default is on.
     */
    public static boolean eventEnabled(AnnouncementType type) {
        return switch (type) {
            case APPROACHING        -> ENABLE_APPROACHING.get();
            case ARRIVAL, ARRIVAL_TERMINAL -> ENABLE_ARRIVAL.get();
            case DEPARTURE, DOOR_CLOSE -> ENABLE_DEPARTURE.get();
            case DELAY_SIGNAL       -> ENABLE_DELAY.get();
            case SIGNAL_WAIT        -> ENABLE_SIGNAL_WAIT.get();
            case SCHEDULE_WAIT      -> ENABLE_SCHEDULE_WAIT.get();
            case SCHEDULE_COMPLETE  -> ENABLE_SCHEDULE_COMPLETE.get();
            case TRANSIT_STATUS     -> ENABLE_TRANSIT_STATUS.get();
            case END_OF_TRACKS      -> ENABLE_END_OF_TRACKS.get();
            case DERAILMENT         -> ENABLE_DERAILMENT.get();
            default                 -> type.defaultEnabled;
        };
    }

    /** Replaces {lang} and {station} placeholders (kept for legacy compat). */
    public static String buildSoundName(String template, String stationName) {
        String lang = LANGUAGE.get();
        String safeStation = sanitize(stationName == null ? "unknown" : stationName);
        return template
            .replace("{lang}", lang)
            .replace("{station}", safeStation);
    }

    /** Sanitizes a station name so it is safe to use inside a file path / token. */
    public static String sanitize(String name) {
        String s = name.toLowerCase();
        s = s.replaceAll("[^a-z0-9_]+", "_");
        s = s.replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "station" : s;
    }
}
