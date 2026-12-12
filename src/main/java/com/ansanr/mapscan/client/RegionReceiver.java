package com.ansanr.mapscan.client;

import com.ansanr.mapscan.RegionDataPayload;
import com.mapsyncer.platform.XaeroReflectionHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;


/**
 * 接收服务端转换好的 region.xaero，写到地图界面真正读取的共享地图目录：
 * <gameDir>/xaero/world-map/Multiplayer_<host>/<dim>/mw$<id>/<rx>_<rz>.zip
 */
public final class RegionReceiver {

    private static final Logger LOG = LoggerFactory.getLogger("sanrqs_client");

    private record Key(String dim, int rx, int rz) {
    }

    private record Buffer(int total, byte[][] parts, int received) {
    }

    private static final Map<Key, Buffer> BUFFERS = new HashMap<>();
    private static int written;

    private RegionReceiver() {
    }

    public static void accept(RegionDataPayload payload, Minecraft client) {
        Key key = new Key(payload.dimension(), payload.regionX(), payload.regionZ());
        Buffer buffer = BUFFERS.get(key);
        if (buffer == null || buffer.total() != payload.total()) {
            buffer = new Buffer(payload.total(), new byte[payload.total()][], 0);
            BUFFERS.put(key, buffer);
        }
        if (payload.index() >= 0 && payload.index() < buffer.total() && buffer.parts()[payload.index()] == null) {
            buffer.parts()[payload.index()] = payload.data();
            buffer = new Buffer(buffer.total(), buffer.parts(), buffer.received() + 1);
            BUFFERS.put(key, buffer);
        }
        if (buffer.received() < buffer.total()) {
            return;
        }
        BUFFERS.remove(key);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : buffer.parts()) {
            if (part == null) {
                LOG.warn("[sanrqs] 区域 {} 缺片，丢弃", key);
                return;
            }
            out.writeBytes(part);
        }
        // 服务端已压成 zip，这里直接落盘

        Path target = resolveTarget(client, key);
        if (target == null) {
            LOG.warn("[sanrqs] 找不到 Xaero 地图目录，跳过 {}", key);
            return;
        }
        try {
            Files.write(target, out.toByteArray());
        } catch (IOException error) {
            LOG.error("[sanrqs] 写入地图文件失败: " + target, error);
            return;
        }
        written++;
        LOG.info("[sanrqs] 已写入地图区域 {} {} -> {} (第 {} 个)", key.dim(), key.rx() + "_" + key.rz(),
                target.getFileName(), written);
        reloadInXaero(key);
    }

    /** 让 Xaero 丢掉内存里的旧区域，重新从磁盘读我们刚写的文件。 */
    private static void reloadInXaero(Key key) {
        try {
            if (!XaeroReflectionHelper.initialize()) {
                LOG.warn("[sanrqs] Xaero 反射初始化失败，无法触发重载");
                return;
            }
            Object region = XaeroReflectionHelper.getLeafMapRegion(Integer.MAX_VALUE, key.rx(), key.rz(), true);
            if (region == null) {
                LOG.warn("[sanrqs] 拿不到 MapRegion {} {}", key.rx(), key.rz());
                return;
            }
            if (!XaeroReflectionHelper.prepareRegionLoad(region)) {
                XaeroReflectionHelper.setLoadState(region, (byte) 0);
                XaeroReflectionHelper.prepareRegionLoad(region);
            }
            XaeroReflectionHelper.setLoadState(region, (byte) 4);
            boolean ok = XaeroReflectionHelper.requestLoad(region, "sanr_mapscan", true);
            LOG.info("[sanrqs] Xaero 重载 {} {} -> {}", key.rx(), key.rz(), ok ? "已请求" : "失败");
        } catch (Throwable error) {
            LOG.warn("[sanrqs] 触发 Xaero 重载异常", error);
        }
    }

    private static Path resolveTarget(Minecraft client, Key key) {
        Path root = FabricLoader.getInstance().getGameDir().resolve("xaero").resolve("world-map");
        String host = "unknown";
        if (client.getCurrentServer() != null) {
            host = client.getCurrentServer().ip;
            int colon = host.indexOf(':');
            if (colon > 0) {
                host = host.substring(0, colon);
            }
        }
        Path serverDir = root.resolve("Multiplayer_" + host);
        Path dimDir = serverDir.resolve(xaeroDim(key.dim()));
        if (!Files.isDirectory(dimDir)) {
            return null;
        }
        Path mwDir = null;
        try (var stream = Files.list(dimDir)) {
            mwDir = stream.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("mw$"))
                    .findFirst().orElse(null);
        } catch (IOException ignored) {
        }
        if (mwDir == null) {
            mwDir = dimDir.resolve("mw$default");
        }
        try {
            Files.createDirectories(mwDir);
        } catch (IOException error) {
            return null;
        }
        return mwDir.resolve(key.rx() + "_" + key.rz() + ".zip");
    }

    private static String xaeroDim(String dim) {
        if (dim.endsWith("the_nether")) {
            return "DIM-1";
        }
        if (dim.endsWith("the_end")) {
            return "DIM1";
        }
        return "null";
    }
}
