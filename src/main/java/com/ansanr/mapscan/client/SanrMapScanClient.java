package com.ansanr.mapscan.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import com.ansanr.mapscan.RegionDataPayload;
import com.ansanr.mapscan.ScanBoxPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端统计：实际收到多少区块、范围在哪，用来判断扫描有没有把远处区块送过来。
 */
public final class SanrMapScanClient implements ClientModInitializer {

    private static final Logger LOG = LoggerFactory.getLogger("sanrqs_client");
    private static int total;
    private static int windowCount;
    private static int minX = Integer.MAX_VALUE;
    private static int maxX = Integer.MIN_VALUE;
    private static int minZ = Integer.MAX_VALUE;
    private static int maxZ = Integer.MIN_VALUE;
    private static int ticks;

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(ScanBoxPayload.TYPE, (payload, context) -> {
            var client = context.client();
            if (client.level == null) {
                return;
            }
            int radius = payload.active()
                    ? payload.radius()
                    : client.options.renderDistance().get();
            client.execute(() -> {
                if (client.level != null) {
                    client.level.getChunkSource().updateViewRadius(Math.max(2, Math.min(48, radius)));
                    LOG.info("[sanrqs] 客户端区块存储范围 -> {}", radius);
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(RegionDataPayload.TYPE, (payload, context) ->
                context.client().execute(() -> RegionReceiver.accept(payload, context.client())));

        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            ChunkPos pos = chunk.getPos();
            total++;
            windowCount++;
            minX = Math.min(minX, pos.x());
            maxX = Math.max(maxX, pos.x());
            minZ = Math.min(minZ, pos.z());
            maxZ = Math.max(maxZ, pos.z());
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ticks++;
            if (ticks % 100 != 0 || windowCount == 0) {
                return;
            }
            String playerPos = "?";
            if (client.player != null) {
                ChunkPos p = client.player.chunkPosition();
                playerPos = p.x() + "," + p.z();
            }
            LOG.info("[sanrqs] 收到区块 +{} 累计 {} 范围 x[{}..{}] z[{}..{}] 玩家区块[{}]",
                    windowCount, total, minX, maxX, minZ, maxZ, playerPos);
            windowCount = 0;
            minX = Integer.MAX_VALUE;
            maxX = Integer.MIN_VALUE;
            minZ = Integer.MAX_VALUE;
            maxZ = Integer.MIN_VALUE;
        });
    }
}
