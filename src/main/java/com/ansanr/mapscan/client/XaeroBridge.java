package com.ansanr.mapscan.client;

/** 反射读取 Xaero 当前的区域缓存哈希，避免编译期依赖。 */
public final class XaeroBridge {

    private static Integer cached;

    private XaeroBridge() {
    }

    public static int regionCacheHash() {
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> worldMap = Class.forName("xaero.map.WorldMap");
            Object settings = worldMap.getField("settings").get(null);
            Object value = settings.getClass().getMethod("getRegionCacheHashCode").invoke(settings);
            cached = (Integer) value;
            return cached;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static void reset() {
        cached = null;
    }
}
