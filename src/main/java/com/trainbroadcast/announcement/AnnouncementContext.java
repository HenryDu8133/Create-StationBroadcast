package com.trainbroadcast.announcement;

import java.util.HashMap;
import java.util.Map;

/**
 * Immutable-ish key/value bag of placeholders passed into the template engine
 * when building an announcement. Any value not set falls back to the empty
 * string so templates can safely reference {@code {next_station}} etc. even
 * when the caller has not populated them.
 *
 * <p>Known placeholders (pack authors are free to invent their own):
 * <ul>
 *   <li>{@code train_name}      – display name of the train</li>
 *   <li>{@code train_id}        – stable numeric/UUID id of the train</li>
 *   <li>{@code current_station} – station the train is stopped at</li>
 *   <li>{@code next_station}    – next destination on the schedule</li>
 *   <li>{@code terminal}        – final terminal of the schedule</li>
 *   <li>{@code line}            – configured line name</li>
 *   <li>{@code platform}        – optional platform number/text</li>
 *   <li>{@code delay_minutes}   – integer delay in minutes</li>
 *   <li>{@code delay_reason}    – string key describing the delay cause</li>
 *   <li>{@code custom_text}     – free-form text for SCHEDULE_MESSAGE</li>
 *   <li>{@code waypoint}        – name of the waypoint being passed</li>
 *   <li>{@code observer}        – name/tag of the Track Observer passed</li>
 *   <li>{@code lang}            – language code from config</li>
 * </ul>
 */
public final class AnnouncementContext {

    private final Map<String, String> values;

    private AnnouncementContext(Map<String, String> values) {
        this.values = values;
    }

    public String get(String key) {
        if (key == null) return "";
        String v = values.get(key);
        return v == null ? "" : v;
    }

    public boolean has(String key) {
        return values.containsKey(key) && !values.get(key).isEmpty();
    }

    public Builder copy() {
        return new Builder(new HashMap<>(values));
    }

    public static Builder builder() {
        return new Builder(new HashMap<>());
    }

    public static final class Builder {
        private final Map<String, String> map;

        Builder(Map<String, String> map) {
            this.map = map;
        }

        public Builder put(String key, Object value) {
            if (key != null && value != null)
                map.put(key, String.valueOf(value));
            return this;
        }

        /**
         * 车次名：写入模板前先对齐成音频库实际使用的车次号，
         * 原名保存在 {@code train_name_raw} 里供日志/界面显示。
         */
        public Builder trainName(String v) {
            String raw = v == null ? "" : v.trim();
            put("train_name_raw", raw);
            return put("train_name", TrainNameTokens.canonical(raw));
        }
        public Builder trainId(Object v)          { return put("train_id", v); }
        public Builder currentStation(String v)   { return put("current_station", v); }
        public Builder nextStation(String v)      { return put("next_station", v); }
        public Builder terminal(String v)         { return put("terminal", v); }
        public Builder line(String v)             { return put("line", v); }
        public Builder platform(String v)         { return put("platform", v); }
        public Builder delayMinutes(int v)        { return put("delay_minutes", v); }
        public Builder delayReason(String v)      { return put("delay_reason", v); }
        public Builder customText(String v)       { return put("custom_text", v); }
        public Builder waypoint(String v)         { return put("waypoint", v); }
        public Builder observer(String v)         { return put("observer", v); }
        public Builder lang(String v)             { return put("lang", v); }

        public AnnouncementContext build() {
            return new AnnouncementContext(Map.copyOf(map));
        }
    }
}
