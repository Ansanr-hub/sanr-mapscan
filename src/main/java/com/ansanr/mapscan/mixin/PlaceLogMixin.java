package com.ansanr.mapscan.mixin;

import com.ansanr.mapscan.PlaceLog;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 记录服务端收到的每一个"使用物品/放置方块"请求，以及处理后的结果。 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlaceLogMixin {

    private static final Logger LOG = LoggerFactory.getLogger("sanr_place");

    @Shadow public ServerPlayer player;

    @Unique
    private static final java.util.Map<java.util.UUID, BlockState> SANR_BEFORE = new java.util.concurrent.ConcurrentHashMap<>();

    @Inject(method = "handleUseItemOn", at = @At("HEAD"))
    private void sanr$beforePlace(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (!PlaceLog.enabled()) {
            return;
        }
        BlockHitResult hit = packet.getHitResult();
        BlockPos pos = hit.getBlockPos();
        ItemStack stack = this.player.getItemInHand(packet.getHand());
        BlockState before = this.player.level().getBlockState(pos);
        Vec3 eye = this.player.getEyePosition();
        double dist = eye.distanceTo(Vec3.atCenterOf(pos));
        SANR_BEFORE.put(this.player.getUUID(), before);
        LOG.info("[PLACE] 收到 {} 手={} pos={} face={} 光标=({},{},{}) 距离={} 手上={}x{} 原方块={} 序列={}",
                this.player.getName().getString(), packet.getHand(), pos, hit.getDirection(),
                String.format("%.2f", hit.getLocation().x - pos.getX()),
                String.format("%.2f", hit.getLocation().y - pos.getY()),
                String.format("%.2f", hit.getLocation().z - pos.getZ()),
                String.format("%.2f", dist), stack.getItem(), stack.getCount(), before, packet.getSequence());
    }

    @Inject(method = "handleUseItemOn", at = @At("RETURN"))
    private void sanr$afterPlace(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (!PlaceLog.enabled()) {
            return;
        }
        BlockPos pos = packet.getHitResult().getBlockPos();
        ItemStack stack = this.player.getItemInHand(packet.getHand());
        BlockState after = this.player.level().getBlockState(pos);
        BlockState before = SANR_BEFORE.remove(this.player.getUUID());
        boolean changed = before == null || !before.equals(after);
        LOG.info("[PLACE] 处理完成 {} pos={} 现在方块={} 手上={}x{} 状态={}",
                this.player.getName().getString(), pos, after, stack.getItem(), stack.getCount(),
                changed ? "已改变" : "未变化");
    }
}
