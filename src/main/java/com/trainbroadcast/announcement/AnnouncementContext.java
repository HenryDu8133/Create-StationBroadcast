package com.trainbroadcast.announcement;

import java.util.HashMap;
import java.util.Map;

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
