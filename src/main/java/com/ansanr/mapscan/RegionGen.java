package com.ansanr.mapscan;

import com.mapsyncer.mca.RegionConverterStandalone;
import com.mapsyncer.server.BlockPropertyResolver;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 照 MapSyncer 的做法：MCA → region.xaero，分片发给客户端写进 mw$<id>/。
 *
 * 性能：转换在单独线程跑，一次只处理一个区域，主线程只负责发包，避免卡 tick。
 */
public final class RegionGen {

    private static final Logger LOGGER = LoggerFactory.getLogger("sanr_mapscan");
    private static final int PART_SIZE = 30_000;
    private static final int THREADS = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 2));
    private static final ExecutorService WORKER = Executors.newFixedThreadPool(THREADS, r -> {
        Thread t = new Thread(r, "sanr-mapscan-convert");
        t.setDaemon(true);
        return t;
    });
    /** 每 tick 最多发多少个包（每包 30KB 压缩后数据）。 */
    private static final int PARTS_PER_TICK = 12;

    private record Task(int rx, int rz, Path mca, int minY, int topY, ServerLevel level) {
    }

    private static UUID owner;
    private static final Deque<Task> QUEUE = new ArrayDeque<>();
    private static int inFlight;
    private static final java.util.Queue<RegionDataPayload> OUTBOX = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static int total;
    private static int done;
    private static int skipped;

    private RegionGen() {
    }

    public static void start(ServerPlayer player, int radiusChunks) {
        if (!QUEUE.isEmpty() || inFlight > 0) {
            player.sendSystemMessage(Component.literal("[SanrMap] 已有转换任务在进行"));
            return;
        }
        ServerLevel level = (ServerLevel) player.level();
        int pcx = player.chunkPosition().x();
        int pcz = player.chunkPosition().z();
        int minY = level.getMinY();
        int topY = level.getMaxY() + 1;

        QUEUE.clear();
        for (int rx = Math.floorDiv(pcx - radiusChunks, 32); rx <= Math.floorDiv(pcx + radiusChunks, 32); rx++) {
            for (int rz = Math.floorDiv(pcz - radiusChunks, 32); rz <= Math.floorDiv(pcz + radiusChunks, 32); rz++) {
                Path mca = regionFile(level, rx, rz);
                if (mca != null) {
                    QUEUE.add(new Task(rx, rz, mca, minY, topY, level));
                }
            }
        }
        owner = player.getUUID();
        total = QUEUE.size();
        done = 0;
        skipped = 0;
        player.sendSystemMessage(Component.literal("[SanrMap] 待转换 " + total + " 个区域，后台进行中"));
        LOGGER.info("[SanrMap] 区域任务开始: 玩家={} 区域数={} 半径={}区块",
                player.getName().getString(), total, radiusChunks);
    }

    /** 两个角点（方块坐标）之间的所有区域。 */
    public static void startArea(ServerPlayer player, int bx1, int bz1, int bx2, int bz2) {
        if (!QUEUE.isEmpty() || inFlight > 0) {
            player.sendSystemMessage(Component.literal("[SanrMap] 已有转换任务在进行"));
            return;
        }
        ServerLevel level = (ServerLevel) player.level();
        int r0x = Math.floorDiv(Math.min(bx1, bx2), 512);
        int r1x = Math.floorDiv(Math.max(bx1, bx2), 512);
        int r0z = Math.floorDiv(Math.min(bz1, bz2), 512);
        int r1z = Math.floorDiv(Math.max(bz1, bz2), 512);
        long count = (long) (r1x - r0x + 1) * (r1z - r0z + 1);
        if (count > 400) {
            player.sendSystemMessage(Component.literal("[SanrMap] 区域太大：" + count + " 个（上限 400）"));
            return;
        }
        int minY = level.getMinY();
        int topY = level.getMaxY() + 1;
        QUEUE.clear();
        int found = 0;
        for (int rx = r0x; rx <= r1x; rx++) {
            for (int rz = r0z; rz <= r1z; rz++) {
                Path mca = regionFile(level, rx, rz);
                if (mca != null) {
                    QUEUE.add(new Task(rx, rz, mca, minY, topY, level));
                    found++;
                }
            }
        }
        owner = player.getUUID();
        total = found;
        done = 0;
        skipped = 0;
        player.sendSystemMessage(Component.literal("[SanrMap] 选中区域 " + count + " 个，找到数据 " + found
                + " 个，预计 " + (found * 3) + " 秒，转换中…"));
        LOGGER.info("[SanrMap] 区域任务开始(框选): 玩家={} 区域={} 有数据={}",
                player.getName().getString(), count, found);
    }

    public static void tick(Iterable<ServerPlayer> players) {
        if (owner == null) {
            return;
        }
        ServerPlayer player = null;
        for (ServerPlayer p : players) {
            if (p.getUUID().equals(owner)) {
                player = p;
                break;
            }
        }
        if (player == null) {
            reset();
            return;
        }

        // 按 tick 限速发包（压缩后每包 30KB，12 包/tick ≈ 360KB）
        int sent = 0;
        while (sent < PARTS_PER_TICK) {
            RegionDataPayload payload = OUTBOX.poll();
            if (payload == null) {
                break;
            }
            ServerPlayNetworking.send(player, payload);
            sent++;
        }

        // 提交新任务（并行度 = THREADS）
        while (inFlight < THREADS && !QUEUE.isEmpty()) {
            Task task = QUEUE.poll();
            inFlight++;
            CompletableFuture.supplyAsync(() -> convertAndPack(task), WORKER)
                    .whenComplete((parts, error) -> {
                        inFlight--;
                        if (error != null || parts == null) {
                            skipped++;
                            LOGGER.error("[SanrMap] 区域转换失败 " + task.rx() + "_" + task.rz(), error);
                            return;
                        }
                        OUTBOX.addAll(parts);
                        done++;
                        LOGGER.info("[SanrMap] 转换完成 {} {} ({} 片) 进度 {}/{}",
                                task.level().dimension().identifier(), task.rx() + "_" + task.rz(),
                                parts.size(), done, total);
                    });
        }

        if (QUEUE.isEmpty() && inFlight == 0 && OUTBOX.isEmpty()) {
            LOGGER.info("[SanrMap] 区域任务完成: 成功={} 跳过={} 共={}", done, skipped, total);
            player.sendSystemMessage(Component.literal("[SanrMap] 转换完成：成功 " + done
                    + "，跳过 " + skipped + "。重开地图查看"));
            reset();
        }
    }

    /** 在工作线程完成：mca → region.xaero → 直接压成 zip 字节 → 切片。 */
    private static java.util.List<RegionDataPayload> convertAndPack(Task task) {
        try {
            RegionConverterStandalone.ConvertedRegion region = RegionConverterStandalone.convertRegion(
                    task.mca(), task.rx(), task.rz(), task.minY(), task.topY(), BlockPropertyResolver.INSTANCE);
            if (region == null) {
                return null;
            }
            byte[] xaero = region.xaeroData();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(1 << 18);
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos)) {
                zos.setLevel(java.util.zip.Deflater.BEST_SPEED);
                zos.putNextEntry(new java.util.zip.ZipEntry("region.xaero"));
                zos.write(xaero);
                zos.closeEntry();
            }
            byte[] zip = bos.toByteArray();
            String dim = task.level().dimension().identifier().toString();
            int parts = Math.max(1, (zip.length + PART_SIZE - 1) / PART_SIZE);
            java.util.List<RegionDataPayload> list = new java.util.ArrayList<>(parts);
            for (int i = 0; i < parts; i++) {
                int from = i * PART_SIZE;
                int to = Math.min(zip.length, from + PART_SIZE);
                list.add(new RegionDataPayload(task.rx(), task.rz(), dim, i, parts,
                        java.util.Arrays.copyOfRange(zip, from, to)));
            }
            LOGGER.info("[SanrMap] {} 原始 {} KB → 压缩 {} KB", task.rx() + "_" + task.rz(),
                    xaero.length / 1024, zip.length / 1024);
            return list;
        } catch (Throwable error) {
            LOGGER.error("[SanrMap] 转换异常 " + task.rx() + "_" + task.rz(), error);
            return null;
        }
    }

    private static void reset() {
        owner = null;
        QUEUE.clear();
        inFlight = 0;
        OUTBOX.clear();
        total = 0;
        done = 0;
        skipped = 0;
    }

    /** 兼容 26.x 新目录与旧目录。 */
    private static Path regionFile(ServerLevel level, int rx, int rz) {
        Path root = level.getServer().getWorldPath(LevelResource.ROOT);
        String name = "r." + rx + "." + rz + ".mca";
        String dim = level.dimension().identifier().getPath();
        List<Path> candidates = new ArrayList<>();
        candidates.add(root.resolve("dimensions").resolve("minecraft").resolve(dim).resolve("region").resolve(name));
        candidates.add(root.resolve("dimensions").resolve(level.dimension().identifier().getNamespace())
                .resolve(dim).resolve("region").resolve(name));
        candidates.add(root.resolve("region").resolve(name));
        candidates.add(root.resolve("DIM-1").resolve("region").resolve(name));
        candidates.add(root.resolve("DIM1").resolve("region").resolve(name));
        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        return null;
    }
}
