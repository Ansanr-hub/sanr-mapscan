package com.ansanr.mapscan;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 客户端 → 服务端：请求扫描某个矩形区域（方块坐标）。x2 = MIN_VALUE 表示只记第一点。 */
public record AreaPayload(int x1, int z1, int x2, int z2) implements CustomPacketPayload {

    public static final Identifier ID = Identifier.fromNamespaceAndPath("sanr_mapscan", "area");
    public static final Type<AreaPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<FriendlyByteBuf, AreaPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeInt(payload.x1());
                buf.writeInt(payload.z1());
                buf.writeInt(payload.x2());
                buf.writeInt(payload.z2());
            },
            buf -> new AreaPayload(buf.readInt(), buf.readInt(), buf.readInt(), buf.readInt()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register() {
        PayloadTypeRegistry.serverboundPlay().register(TYPE, CODEC);
    }

    public boolean singleCorner() {
        return this.x2 == Integer.MIN_VALUE;
    }
}
