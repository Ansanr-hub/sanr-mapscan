package com.ansanr.mapscan.client;

/** 客户端放置日志开关。 */
public final class PlaceSendLog {

    private static volatile boolean enabled;
    private static int count;

    private PlaceSendLog() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
        count = 0;
    }

    public static int next() {
        return ++count;
    }
}
