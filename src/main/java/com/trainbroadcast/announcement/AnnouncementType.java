package com.trainbroadcast.announcement;

import java.util.Locale;

import net.minecraft.network.chat.Component;

public enum AnnouncementType {
    APPROACHING(true),
    ARRIVAL(true),
    ARRIVAL_TERMINAL(true),
    DEPARTURE(true),
    DOOR_CLOSE(true),
    DELAY_SIGNAL(true),
    CANCELLED(true),
    SIGNAL_WAIT(true),
    SCHEDULE_WAIT(true),
    SCHEDULE_COMPLETE(true),
    SCHEDULE_MESSAGE(true),
    TRANSIT_STATUS(true),
    END_OF_TRACKS(true),
    DERAILMENT(true),
    TRACK_OBSERVER(true),
    WAYPOINT(true);

    public final boolean defaultEnabled;

    AnnouncementType(boolean defaultEnabled) {
        this.defaultEnabled = defaultEnabled;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Translation key for the display name, e.g. {@code create_stationbroadcast.announcement.approaching}. */
    public String translationKey() {
        return "create_stationbroadcast.announcement." + id();
    }

    /** Localized display name (resolved against the current client locale). */
    public Component displayName() {
        return Component.translatable(translationKey());
    }

    /** Resolved display name as a plain string, for log output and legacy string contexts. */
    public String displayNameString() {
        return displayName().getString();
    }

    public static AnnouncementType byId(String id) {
        if (id == null) return null;
        for (AnnouncementType t : values())
            if (t.id().equals(id))
                return t;
        return null;
    }
}
