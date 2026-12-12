package com.ansanr.mapscan;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionLevel;

/**
 * /sanrmap scan <半径> [秒] [circle|square]
 * 站着不动就能让服务端把周围区块推给客户端，Xaero 地图会自动记录。
 */
public final class SanrMapScan implements ModInitializer {

    private record PendingArea(ServerPlayer player, int x1, int z1, int x2, int z2) {
    }

    private static final java.util.Queue<PendingArea> PENDING = new java.util.concurrent.ConcurrentLinkedQueue<>();

    private static final int DEFAULT_SECONDS = 40;

    @Override
    public void onInitialize() {
        AreaPayload.register();
        ScanBoxPayload.register();
        RegionDataPayload.register();
        if (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType()
                == net.fabricmc.api.EnvType.SERVER) {
            registerReceiver();
        }
        registerCommands();
    }

    private static void registerReceiver() {
        ServerPlayNetworking.registerGlobalReceiver(AreaPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            if (payload.singleCorner()) {
                player.sendSystemMessage(Component.literal("[SanrMap] 已记录第一角 (" + payload.x1() + ", "
                        + payload.z1() + ")，再在地图上 Shift+右键 点第二角"));
                return;
            }
            PENDING.add(new PendingArea(player, payload.x1(), payload.z1(), payload.x2(), payload.z2()));
        });
    }

    private static void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) -> {
            ArgumentBuilder<CommandSourceStack, ?> radiusNode = Commands.argument("radius",
                            IntegerArgumentType.integer(4, 48))
                    .executes(ctx -> run(ctx, false, DEFAULT_SECONDS))
                    .then(shape("circle", true, DEFAULT_SECONDS))
                    .then(shape("square", false, DEFAULT_SECONDS))
                    .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 300))
                            .executes(ctx -> run(ctx, false, IntegerArgumentType.getInteger(ctx, "seconds")))
                            .then(shape("circle", true, -1))
                            .then(shape("square", false, -1)));

            ArgumentBuilder<CommandSourceStack, ?> sweepRadius = Commands.argument("tileRadius",
                            IntegerArgumentType.integer(3, 16))
                    .then(Commands.argument("rings", IntegerArgumentType.integer(1, 6))
                            .executes(ctx -> startSweep(ctx, false, 5))
                            .then(shapeSweep("circle", true, 5))
                            .then(shapeSweep("square", false, 5))
                            .then(Commands.argument("dwell", IntegerArgumentType.integer(2, 30))
                                    .executes(ctx -> startSweep(ctx, false, IntegerArgumentType.getInteger(ctx, "dwell")))
                                    .then(shapeSweep("circle", true, -1))
                                    .then(shapeSweep("square", false, -1))));

            dispatcher.register(Commands.literal("sanrmap")
                    .requires(source -> source.permissions().hasPermission(
                            new Permission.HasCommandLevel(PermissionLevel.GAMEMASTERS)))
                    .then(Commands.literal("scan").then(radiusNode))
                    .then(Commands.literal("sweep").then(sweepRadius))
                    .then(Commands.literal("area").then(areaNode()))
                    .then(Commands.literal("placefix")
                            .then(Commands.literal("on").executes(ctx -> {
                                PlaceFix.setEnabled(true);
                                ctx.getSource().sendSuccess(() -> Component.literal("[SanrMap] 放置距离校验已放宽"), false);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                PlaceFix.setEnabled(false);
                                ctx.getSource().sendSuccess(() -> Component.literal("[SanrMap] 放置距离校验已恢复"), false);
                                return 1;
                            })))
                    .then(Commands.literal("placelog")
                            .then(Commands.literal("on").executes(ctx -> {
                                PlaceLog.setEnabled(true);
                                ctx.getSource().sendSuccess(() -> Component.literal("[SanrMap] 放置日志已开启"), false);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                PlaceLog.setEnabled(false);
                                ctx.getSource().sendSuccess(() -> Component.literal("[SanrMap] 放置日志已关闭"), false);
                                return 1;
                            })))
                    .then(Commands.literal("gen")
                            .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                                    .executes(ctx -> {
                                        try {
                                            ServerPlayer p = ctx.getSource().getPlayerOrException();
                                            int radius = IntegerArgumentType.getInteger(ctx, "radius");
                                            RegionGen.start(p, radius);
                                            return 1;
                                        } catch (Exception e) {
                                            ctx.getSource().sendFailure(Component.literal("[SanrMap] 生成失败: " + e));
                                            return 0;
                                        }
                                    })))
                    .then(Commands.literal("stop").executes(ctx -> {
                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                        ViewBoost.clear(player);
                        Sweep.cancel(List.of(player));
                        ((ServerLevel) player.level()).getChunkSource().move(player);
                        ctx.getSource().sendSuccess(() -> Component.literal("[SanrMap] 已停止"), false);
                        return 1;
                    })));
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ViewBoost.tick(server.getPlayerList().getPlayers());
            Sweep.tick(server.getPlayerList().getPlayers());
            RegionGen.tick(server.getPlayerList().getPlayers());
            PendingArea pending = PENDING.poll();
            if (pending != null) {
                try {
                    if (pending.player().isRemoved()) {
                        return;
                    }
                    beginArea(pending.player(), pending.x1(), pending.z1(), pending.x2(), pending.z2());
                } catch (Throwable error) {
                    pending.player().sendSystemMessage(Component.literal("[SanrMap] 启动扫描失败: " + error.getMessage()));
                    org.slf4j.LoggerFactory.getLogger("sanr_mapscan").error("[SanrMap] 启动扫描失败", error);
                }
            }
        });
    }

    private static LiteralArgumentBuilder<CommandSourceStack> shape(String name, boolean circle, int seconds) {
        return Commands.literal(name).executes(ctx -> run(ctx, circle, seconds));
    }

    private static ArgumentBuilder<CommandSourceStack, ?> areaNode() {
        return Commands.argument("x1", IntegerArgumentType.integer())
                .then(Commands.argument("z1", IntegerArgumentType.integer())
                        .then(Commands.argument("x2", IntegerArgumentType.integer())
                                .then(Commands.argument("z2", IntegerArgumentType.integer())
                                        .executes(ctx -> startArea(ctx, 8, 5))
                                        .then(Commands.argument("tileHalf", IntegerArgumentType.integer(2, 24))
                                                .executes(ctx -> startArea(ctx, IntegerArgumentType.getInteger(ctx, "tileHalf"), 5))
                                                .then(Commands.argument("dwell", IntegerArgumentType.integer(2, 30))
                                                        .executes(ctx -> startArea(ctx,
                                                                IntegerArgumentType.getInteger(ctx, "tileHalf"),
                                                                IntegerArgumentType.getInteger(ctx, "dwell"))))))));
    }

    /** 客户端点选后调用：自动估算每块停留时间。 */
    private static void beginArea(ServerPlayer player, int x1, int z1, int x2, int z2) {
        RegionGen.startArea(player, x1, z1, x2, z2);
    }

    private static long chunkCount(int x1, int z1, int x2, int z2) {
        int minCx = Math.min(x1, x2) >> 4;
        int maxCx = Math.max(x1, x2) >> 4;
        int minCz = Math.min(z1, z2) >> 4;
        int maxCz = Math.max(z1, z2) >> 4;
        return (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
    }

    /** 按每块区块数估算停留时间：约 60 区块/秒。 */
    private static int autoDwell(int tileHalf) {
        int perTile = (tileHalf * 2 + 1) * (tileHalf * 2 + 1);
        return Math.max(3, Math.min(15, perTile / 60));
    }

    private static int startArea(CommandContext<CommandSourceStack> ctx, int tileHalf, int dwell) {
        ServerPlayer player;
        try {
            player = ctx.getSource().getPlayerOrException();
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[SanrMap] 必须由玩家执行"));
            return 0;
        }
        int x1 = IntegerArgumentType.getInteger(ctx, "x1");
        int z1 = IntegerArgumentType.getInteger(ctx, "z1");
        int x2 = IntegerArgumentType.getInteger(ctx, "x2");
        int z2 = IntegerArgumentType.getInteger(ctx, "z2");

        int minCx = Math.min(x1, x2) >> 4;
        int maxCx = Math.max(x1, x2) >> 4;
        int minCz = Math.min(z1, z2) >> 4;
        int maxCz = Math.max(z1, z2) >> 4;
        long chunks = (long) (maxCx - minCx + 1) * (maxCz - minCz + 1);
        if (chunks > 40000L) {
            player.sendSystemMessage(Component.literal("[SanrMap] 区域太大：" + chunks
                    + " 区块，请缩小到 4 万以内"));
            return 0;
        }
        Sweep.startArea(player, x1, z1, x2, z2, tileHalf, dwell <= 0 ? autoDwell(tileHalf) : dwell);
        player.sendSystemMessage(Component.literal("[SanrMap] 区域扫描：" + chunks + " 区块，"
                + ((maxCx - minCx + 1) * 16) + "×" + ((maxCz - minCz + 1) * 16) + " 方块，逐块进行"));
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> shapeSweep(String name, boolean circle, int dwell) {
        return Commands.literal(name).executes(ctx -> startSweep(ctx, circle, dwell));
    }

    private static int startSweep(CommandContext<CommandSourceStack> ctx, boolean circle, int dwellSeconds) {
        ServerPlayer player;
        try {
            player = ctx.getSource().getPlayerOrException();
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[SanrMap] 必须由玩家执行"));
            return 0;
        }
        int tileRadius = IntegerArgumentType.getInteger(ctx, "tileRadius");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        int dwell = dwellSeconds <= 0 ? IntegerArgumentType.getInteger(ctx, "dwell") : dwellSeconds;
        Sweep.startGrid(player, tileRadius, rings, dwell);
        int perTile = (tileRadius * 2 + 1) * (tileRadius * 2 + 1);
        int totalTiles = (rings * 2 + 1) * (rings * 2 + 1);
        player.sendSystemMessage(Component.literal("[SanrMap] 网格扫描开始：" + totalTiles + " 块 × "
                + perTile + " 区块 = 约 " + (totalTiles * perTile) + " 区块，每块 " + dwell
                + " 秒，逐环扩张，进度显示在动作栏"));
        return 1;
    }

    private static int run(CommandContext<CommandSourceStack> ctx, boolean circle, int seconds) {
        ServerPlayer player;
        try {
            player = ctx.getSource().getPlayerOrException();
        } catch (Exception e) {
            ctx.getSource().sendFailure(Component.literal("[SanrMap] 必须由玩家执行"));
            return 0;
        }
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        int secs = seconds <= 0 ? IntegerArgumentType.getInteger(ctx, "seconds") : seconds;
        ViewBoost.apply(player, radius, secs, circle);
        ((ServerLevel) player.level()).getChunkSource().move(player);
        String shapeName = circle ? "圆形" : "方形";
        player.sendSystemMessage(Component.literal("[SanrMap] " + shapeName + " 目标半径 " + radius
                + " 区块，逐环扩张，持续 " + secs + " 秒（站着不动即可）"));
        return 1;
    }
}
