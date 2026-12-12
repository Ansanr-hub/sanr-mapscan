package com.ansanr.mapscan;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/** 两个角点的状态与发送，独立于 mixin（mixin 类里不能有非 private 的静态方法）。 */
public final class SanrCornerState {

    private static int cornerX;
    private static int cornerZ;
    private static boolean armed;

    private SanrCornerState() {
    }

    public static void pick(int x, int z) {
        if (!armed) {
            cornerX = x;
            cornerZ = z;
            armed = true;
            ClientPlayNetworking.send(new AreaPayload(x, z, Integer.MIN_VALUE, 0));
        } else {
            ClientPlayNetworking.send(new AreaPayload(cornerX, cornerZ, x, z));
            armed = false;
        }
    }

    public static void reset() {
        armed = false;
    }
}
