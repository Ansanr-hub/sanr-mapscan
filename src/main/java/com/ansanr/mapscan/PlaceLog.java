package com.ansanr.mapscan;

/** 放置日志开关。 */
public final class PlaceLog {

    private static volatile boolean enabled;

    private PlaceLog() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }
}
