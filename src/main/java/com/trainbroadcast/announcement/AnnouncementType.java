package com.trainbroadcast.announcement;

import java.util.Locale;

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

    public String displayName() {
        return switch (this) {
            case APPROACHING -> "进站预告";
            case ARRIVAL -> "到站广播";
            case ARRIVAL_TERMINAL -> "终到广播";
            case DEPARTURE -> "发车广播";
            case DOOR_CLOSE -> "关门提示";
            case DELAY_SIGNAL -> "晚点信息";
            case CANCELLED -> "车次取消";
            case SIGNAL_WAIT -> "信号等待";
            case SCHEDULE_WAIT -> "时刻表等待";
            case SCHEDULE_COMPLETE -> "时刻表完成";
            case SCHEDULE_MESSAGE -> "时刻表消息";
            case TRANSIT_STATUS -> "运行状态";
            case END_OF_TRACKS -> "线路受阻";
            case DERAILMENT -> "脱轨告警";
            case TRACK_OBSERVER -> "观测点";
            case WAYPOINT -> "途经点";
        };
    }

    public static AnnouncementType byId(String id) {
        if (id == null) return null;
        for (AnnouncementType t : values())
            if (t.id().equals(id))
                return t;
        return null;
    }
}
