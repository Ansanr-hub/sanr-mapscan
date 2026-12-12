package com.ansanr.mapscan;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * 逐环扩张的区块范围。
 * 每 STEP_MS 只把半径 +1，服务端就只发新增的那一圈，避免一次性几千个区块造成卡顿。
 */
public final class ViewBoost {

    public record Boost(ChunkPos center, int radius, boolean circle, long deadline) {
    }

    /** 每环基础间隔（毫秒），再按当前半径加权：环越大，新增区块越多，间隔越长。 */
    private static final long STEP_MS = 150L;
    private static final long STEP_PER_RING_MS = 25L;

    private record State(ChunkPos center, int target, int current, boolean circle, long deadline, long nextStep) {
    }

    private static final Map<UUID, State> ACTIVE = new HashMap<>();

    private ViewBoost() {
    }

    public static void apply(ServerPlayer player, int target, int seconds, boolean circle) {
        int start = Math.min(8, target);
        ACTIVE.put(player.getUUID(), new State(player.chunkPosition(), target, start, circle,
                System.currentTimeMillis() + seconds * 1000L, 0L));
    }

    public static Boost boostFor(ChunkPos center) {
        long now = System.currentTimeMillis();
        for (State state : ACTIVE.values()) {
            if (state.deadline() > now && state.center().equals(center)) {
                return new Boost(state.center(), state.current(), state.circle(), state.deadline());
            }
        }
        return null;
    }

    public static int radiusOf(ServerPlayer player) {
        State state = ACTIVE.get(player.getUUID());
        return state == null || state.deadline() <= System.currentTimeMillis() ? 0 : state.current();
    }

    public static void tick(Iterable<ServerPlayer> players) {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, State>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, State> entry = it.next();
            State state = entry.getValue();
            ServerPlayer owner = find(players, entry.getKey());

            if (state.deadline() <= now) {
                it.remove();
                if (owner != null) {
                    move(owner);
                }
                continue;
            }
            if (state.current() >= state.target() || now < state.nextStep() || owner == null) {
                continue;
            }
            entry.setValue(new State(state.center(), state.target(), state.current() + 1,
                    state.circle(), state.deadline(), now + STEP_MS + (long) state.current() * STEP_PER_RING_MS));
            move(owner);
        }
    }

    private static ServerPlayer find(Iterable<ServerPlayer> players, UUID id) {
        for (ServerPlayer player : players) {
            if (player.getUUID().equals(id)) {
                return player;
            }
        }
        return null;
    }

    private static void move(ServerPlayer player) {
        ((ServerLevel) player.level()).getChunkSource().move(player);
    }

    public static void clear(ServerPlayer player) {
        ACTIVE.remove(player.getUUID());
    }
}
