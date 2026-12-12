package com.ansanr.mapscan;

/** 放置距离/命中点校验放宽开关。 */
public final class PlaceFix {

    private static volatile boolean enabled;

    private PlaceFix() {
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }
}
