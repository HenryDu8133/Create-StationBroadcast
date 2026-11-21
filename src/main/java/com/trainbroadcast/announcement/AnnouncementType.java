package com.trainbroadcast.announcement;

import java.util.Locale;

/**
 * All broadcastable train event types. Pack authors can assign custom text
 * templates (and thus audio-token sequences) to each type individually, both
 * globally and per-station.
 */
public enum AnnouncementType {
    /** Train is approaching a named station within the configured distance. */
    APPROACHING(true),
    /** Train has stopped at a station which is NOT the schedule terminal. */
    ARRIVAL(true),
    /** Train has stopped at the final terminal station of its schedule. */
    ARRIVAL_TERMINAL(true),
    /** Train has left a station and is heading for the next destination. */
    DEPARTURE(true),
    /** Doors are about to close (played shortly before the scheduled departure). */
    DOOR_CLOSE(true),
    /** Train is delayed waiting for a Create train signal. */
    DELAY_SIGNAL(true),
    /** Train is held at a signal for longer than the delay threshold. */
    SIGNAL_WAIT(true),
    /** Train is dwelling because a schedule condition has not been met yet. */
    SCHEDULE_WAIT(true),
    /** A non-cyclic schedule has run to completion (last entry executed). */
    SCHEDULE_COMPLETE(true),
    /** A custom "schedule message" instruction fired by a schedule entry. */
    SCHEDULE_MESSAGE(true),
    /** Navigation recovered after a path was lost, or the path was lost. */
    TRANSIT_STATUS(true),
    /** The train has no valid path and is blocked at the end of tracks. */
    END_OF_TRACKS(true),
    /** Train derailed, or recovered after derailment. */
    DERAILMENT(true),
    /** Train passed a Track Observer block. */
    TRACK_OBSERVER(true),
    /** Train is passing a designated waypoint (Steam 'n' Rails style). */
    WAYPOINT(true);

    public final boolean defaultEnabled;

    AnnouncementType(boolean defaultEnabled) {
        this.defaultEnabled = defaultEnabled;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static AnnouncementType byId(String id) {
        if (id == null) return null;
        for (AnnouncementType t : values())
            if (t.id().equals(id))
                return t;
        return null;
    }
}
