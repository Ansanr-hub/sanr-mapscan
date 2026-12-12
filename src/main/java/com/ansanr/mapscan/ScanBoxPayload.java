package com.ansanr.mapscan;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 服务端 → 客户端：扫描期间把客户端区块存储范围放大到 radius，结束后恢复。 */
public record ScanBoxPayload(int radius, boolean active) implements CustomPacketPayload {

    public static final Identifier ID = Identifier.fromNamespaceAndPath("sanr_mapscan", "scanbox");
    public static final Type<ScanBoxPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<FriendlyByteBuf, ScanBoxPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.radius());
                buf.writeBoolean(payload.active());
            },
            buf -> new ScanBoxPayload(buf.readVarInt(), buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC);
    }
}
