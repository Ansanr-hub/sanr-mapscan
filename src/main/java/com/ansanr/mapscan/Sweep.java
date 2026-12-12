package com.ansanr.mapscan;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/**
 * 网格扫描：直接把区块包发给客户端，不依赖 ChunkMap 的追踪视图与待发送队列。
 *
 * 流程（每块、每环）：
 *   1. setChunkForced 让服务端真正加载这些区块
 *   2. 等 getChunkNow 确认已加载
 *   3. 直接构造 ClientboundLevelChunkWithLightPacket 发给该玩家（限速）
 *   4. 全部发完后延迟发 forget 包，释放客户端内存
 */
public final class Sweep {

    private static final Logger LOGGER = LoggerFactory.getLogger("sanr_mapscan");

    /** 每 tick 最多发几个区块包，避免带宽抖动。 */
    private static final int SEND_PER_TICK = 8;
    /** 发完之后多久通知客户端卸载，给地图记录留时间。 */
    private static final long FORGET_DELAY_MS = 15000L;

    public record Job(UUID owner, long deadline, int maxRange, ServerLevel level) {
    }

    /** 一块矩形区域（区块坐标，含边界），从中心逐环扩张。 */
    public record Tile(int x0, int z0, int x1, int z1, int cx, int cz) {

        public int half() {
            return Math.max(Math.max(this.cx - this.x0, this.x1 - this.cx),
                    Math.max(this.cz - this.z0, this.z1 - this.cz));
        }

        public List<ChunkPos> ring(int k) {
            List<ChunkPos> list = new ArrayList<>();
            for (int dx = -k; dx <= k; dx++) {
                for (int dz = -k; dz <= k; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != k) {
                        continue;
                    }
                    int x = this.cx + dx;
                    int z = this.cz + dz;
                    if (x < this.x0 || x > this.x1 || z < this.z0 || z > this.z1) {
                        continue;
                    }
                    list.add(new ChunkPos(x, z));
                }
            }
            return list;
        }

        public int chunks(int k) {
            return ringCount(k);
        }

        private int ringCount(int k) {
            int count = 0;
            for (int dx = -k; dx <= k; dx++) {
                for (int dz = -k; dz <= k; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != k) {
                        continue;
                    }
                    int x = this.cx + dx;
                    int z = this.cz + dz;
                    if (x >= this.x0 && x <= this.x1 && z >= this.z0 && z <= this.z1) {
                        count++;
                    }
                }
            }
            return count;
        }

        public int fullChunks() {
            return (this.x1 - this.x0 + 1) * (this.z1 - this.z0 + 1);
        }
    }

    private record Forget(long deadline, List<ChunkPos> chunks, ServerLevel level, UUID owner) {
    }

    private static Job job;
    private static List<Tile> tiles = List.of();
    private static int index;
    private static int ring;
    private static boolean ringForced;
    private static long ringDeadline;
    private static final List<ChunkPos> FORCED = new ArrayList<>();
    private static final Deque<ChunkPos> SEND_QUEUE = new ArrayDeque<>();
    private static final List<ChunkPos> SENT = new ArrayList<>();
    private static final Deque<Forget> FORGETS = new ArrayDeque<>();
    private static long dwellMs;
    private static int sentTotal;
    private static int totalChunks;

    private Sweep() {
    }

    public static boolean active() {
        return job != null;
    }

    public static int totalTiles() {
        return tiles.size();
    }

    public static void startGrid(ServerPlayer player, int tileRadius, int rings, int dwellSeconds) {
        ChunkPos origin = player.chunkPosition();
        int side = tileRadius * 2 + 1;
        List<Tile> list = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) {
                int x0 = origin.x() + dx * side;
                int z0 = origin.z() + dz * side;
                list.add(new Tile(x0, z0, x0 + side - 1, z0 + side - 1, x0 + tileRadius, z0 + tileRadius));
            }
        }
        begin(player, list, dwellSeconds);
    }

    public static void startArea(ServerPlayer player, int bx1, int bz1, int bx2, int bz2, int tileHalf, int dwellSeconds) {
        int minCx = Math.min(bx1, bx2) >> 4;
        int maxCx = Math.max(bx1, bx2) >> 4;
        int minCz = Math.min(bz1, bz2) >> 4;
        int maxCz = Math.max(bz1, bz2) >> 4;
        int side = tileHalf * 2 + 1;

        List<Tile> list = new ArrayList<>();
        for (int x = minCx; x <= maxCx; x += side) {
            for (int z = minCz; z <= maxCz; z += side) {
                int x1 = Math.min(x + side - 1, maxCx);
                int z1 = Math.min(z + side - 1, maxCz);
                list.add(new Tile(x, z, x1, z1, (x + x1) / 2, (z + z1) / 2));
            }
        }
        begin(player, list, dwellSeconds);
    }

    private static void begin(ServerPlayer player, List<Tile> list, int dwellSeconds) {
        if (list.isEmpty()) {
            LOGGER.warn("[SanrMap] 区域为空");
            return;
        }
        ChunkPos origin = player.chunkPosition();
        list.sort((a, b) -> Integer.compare(
                Math.abs(a.cx() - origin.x()) + Math.abs(a.cz() - origin.z()),
                Math.abs(b.cx() - origin.x()) + Math.abs(b.cz() - origin.z())));

        int maxRange = 0;
        int sum = 0;
        for (Tile tile : list) {
            int distance = Math.max(Math.abs(tile.cx() - origin.x()), Math.abs(tile.cz() - origin.z()));
            maxRange = Math.max(maxRange, distance + tile.half());
            sum += tile.fullChunks();
        }

        tiles = list;
        index = 0;
        ring = 1;
        ringForced = false;
        ringDeadline = 0L;
        dwellMs = Math.max(2000L, dwellSeconds * 1000L);
        FORCED.clear();
        SEND_QUEUE.clear();
        SENT.clear();
        sentTotal = 0;
        totalChunks = sum;

        long budget = (long) list.size() * 30000L + 120000L;
        job = new Job(player.getUUID(), System.currentTimeMillis() + budget, maxRange + 64,
                (ServerLevel) player.level());
        int storageRadius = Math.min(48, maxRange + 4);
        ServerPlayNetworking.send(player, new ScanBoxPayload(storageRadius, true));
        LOGGER.info("[SanrMap] 开始扫描: 玩家={} 块数={} 区块总数={} 最远={} 客户端存储半径={} 每环超时={}ms",
                player.getName().getString(), list.size(), sum, maxRange, storageRadius, dwellMs);
    }

    public static void tick(Iterable<ServerPlayer> players) {
        processForgets(players);
        if (job == null) {
            return;
        }
        try {
            tickJob(players);
        } catch (Throwable error) {
            LOGGER.error("[SanrMap] 扫描异常，已停止", error);
            try {
                stop(players);
            } catch (Throwable ignored) {
                job = null;
                tiles = List.of();
            }
        }
    }

    private static void tickJob(Iterable<ServerPlayer> players) {
        long now = System.currentTimeMillis();
        ServerPlayer owner = find(players, job.owner());
        if (owner == null || now > job.deadline()) {
            stop(players);
            return;
        }
        if (owner.level() != job.level()) {
            owner.sendSystemMessage(Component.literal("[SanrMap] 维度变化，已停止"));
            stop(players);
            return;
        }
        // 先把待发送队列消化掉（限速），再判断是否完成
        drainQueue(owner);

        if (index >= tiles.size()) {
            if (SEND_QUEUE.isEmpty()) {
                finish(owner, players);
            }
            return;
        }

        Tile tile = tiles.get(index);
        ChunkPos pc = owner.chunkPosition();
        int far = Math.max(Math.abs(pc.x() - tile.cx()), Math.abs(pc.z() - tile.cz()));
        if (far > job.maxRange() || far > 160) {
            owner.sendSystemMessage(Component.literal("[SanrMap] 离扫描区域太远，已停止"));
            stop(players);
            return;
        }

        if (!SEND_QUEUE.isEmpty()) {
            return;
        }

        // 2) 当前环还没强制加载 → 强制并等待
        if (!ringForced) {
            List<ChunkPos> cells = tile.ring(ring);
            int forced = 0;
            for (ChunkPos pos : cells) {
                if (((ServerLevel) owner.level()).setChunkForced(pos.x(), pos.z(), true)) {
                    FORCED.add(pos);
                    forced++;
                }
            }
            ringForced = true;
            ringDeadline = now + dwellMs;
            LOGGER.info("[SanrMap] 第 {}/{} 块 第 {} 环: {} 个区块，强制加载 {}",
                    index + 1, tiles.size(), ring, cells.size(), forced);
            return;
        }

        // 3) 等加载完成
        List<ChunkPos> cells = tile.ring(ring);
        int loaded = 0;
        for (ChunkPos pos : cells) {
            if (((ServerLevel) owner.level()).getChunkSource().getChunkNow(pos.x(), pos.z()) != null) {
                loaded++;
            }
        }
        if (loaded < cells.size() && now < ringDeadline) {
            if (owner.tickCount % 40 == 0) {
                LOGGER.info("[SanrMap] 等待第 {} 环加载: {}/{}", ring, loaded, cells.size());
                showProgress(owner, loaded, cells.size());
            }
            return;
        }

        // 4) 加载完成 → 入发送队列
        LOGGER.info("[SanrMap] 第 {}/{} 块 第 {} 环就绪: {}/{}，入队发送",
                index + 1, tiles.size(), ring, loaded, cells.size());
        SEND_QUEUE.addAll(cells);
        ringForced = false;

        if (ring >= tile.half()) {
            index++;
            ring = 1;
        } else {
            ring++;
        }
        showProgress(owner, loaded, cells.size());
    }

    private static void drainQueue(ServerPlayer owner) {
        int sent = 0;
        while (!SEND_QUEUE.isEmpty() && sent < SEND_PER_TICK) {
            ChunkPos pos = SEND_QUEUE.poll();
            if (sendChunk(owner, (ServerLevel) owner.level(), pos)) {
                SENT.add(pos);
                sentTotal++;
            }
            sent++;
        }
    }

    private static void finish(ServerPlayer owner, Iterable<ServerPlayer> players) {
        owner.sendSystemMessage(Component.literal("[SanrMap] 扫描完成，共发送 " + sentTotal + " 个区块"));
        LOGGER.info("[SanrMap] 全部完成: {} 块, 发送 {} / {} 区块", tiles.size(), sentTotal, totalChunks);
        stop(players);
    }

    /** 直接构造区块包发给玩家；成功返回 true。 */
    private static boolean sendChunk(ServerPlayer player, ServerLevel level, ChunkPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
        if (chunk == null) {
            return false;
        }
        int sections = level.getSectionsCount() + 2;
        BitSet sky = new BitSet(sections);
        sky.set(0, sections);
        BitSet block = new BitSet(sections);
        block.set(0, sections);
        player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), sky, block));
        return true;
    }

    private static void processForgets(Iterable<ServerPlayer> players) {
        long now = System.currentTimeMillis();
        while (!FORGETS.isEmpty() && FORGETS.peek().deadline() <= now) {
            Forget forget = FORGETS.poll();
            ServerPlayer owner = find(players, forget.owner());
            if (owner == null) {
                continue;
            }
            for (ChunkPos pos : forget.chunks()) {
                owner.connection.send(new ClientboundForgetLevelChunkPacket(pos));
                forget.level().setChunkForced(pos.x(), pos.z(), false);
            }
        }
    }

    private static void showProgress(ServerPlayer owner, int ringLoaded, int ringSize) {
        if (job == null || index >= tiles.size()) {
            return;
        }
        int percent = totalChunks == 0 ? 0 : Math.min(100, sentTotal * 100 / totalChunks);
        String text = String.format("\u00A7b扫描 \u00A7f%d/%d \u00A77块  \u00A7b本环 \u00A7f%d/%d"
                        + "  \u00A7b已发 \u00A7f%d/%d  \u00A7e%d%%",
                index + 1, tiles.size(), ringLoaded, ringSize, sentTotal, totalChunks, percent);
        owner.connection.send(new ClientboundSetActionBarTextPacket(Component.literal(text)));
    }

    private static ServerPlayer find(Iterable<ServerPlayer> players, UUID id) {
        for (ServerPlayer player : players) {
            if (player.getUUID().equals(id)) {
                return player;
            }
        }
        return null;
    }

    public static void stop(Iterable<ServerPlayer> players) {
        if (job == null) {
            return;
        }
        LOGGER.info("[SanrMap] 扫描结束: 已发送 {} / {} 区块", sentTotal, totalChunks);
        ServerLevel level = job.level();
        UUID owner = job.owner();
        ServerPlayer online = find(players, owner);
        if (online != null) {
            ServerPlayNetworking.send(online, new ScanBoxPayload(0, false));
        }
        job = null;
        tiles = List.of();
        SEND_QUEUE.clear();
        FORCED.clear();
        ring = 1;
        index = 0;
        ringForced = false;
        if (!SENT.isEmpty()) {
            FORGETS.add(new Forget(System.currentTimeMillis() + FORGET_DELAY_MS, new ArrayList<>(SENT), level, owner));
        }
        SENT.clear();
    }

    public static void cancel(Iterable<ServerPlayer> players) {
        stop(players);
    }
}
