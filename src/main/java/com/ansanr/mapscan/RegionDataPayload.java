package com.ansanr.mapscan;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 服务端 → 客户端：一个 Xaero 区域文件的原始字节（分片传输）。 */
public record RegionDataPayload(int regionX, int regionZ, String dimension, int index, int total, byte[] data)
        implements CustomPacketPayload {

    public static final Identifier ID = Identifier.fromNamespaceAndPath("sanr_mapscan", "region");
    public static final Type<RegionDataPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<FriendlyByteBuf, RegionDataPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.regionX());
                buf.writeVarInt(p.regionZ());
                buf.writeUtf(p.dimension());
                buf.writeVarInt(p.index());
                buf.writeVarInt(p.total());
                buf.writeByteArray(p.data());
            },
            buf -> new RegionDataPayload(buf.readVarInt(), buf.readVarInt(), buf.readUtf(),
                    buf.readVarInt(), buf.readVarInt(), buf.readByteArray()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC);
    }
}
