package com.ansanr.mapscan.mixin;

import com.ansanr.mapscan.PlaceFix;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 放宽放置校验：命中点不在目标方块附近时，用方块中心重新构造命中点再执行，
 * 避免服务端 "too far away from hit block" 直接丢弃（投影打印机常见）。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlaceFixMixin {

    @Shadow public ServerPlayer player;

    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void sanr$relaxHit(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        if (!PlaceFix.enabled()) {
            return;
        }
        BlockHitResult hit = packet.getHitResult();
        BlockPos pos = hit.getBlockPos();
        Vec3 location = hit.getLocation();
        double dx = location.x - pos.getX();
        double dy = location.y - pos.getY();
        double dz = location.z - pos.getZ();
        boolean inside = dx >= -1.0D && dx <= 2.0D && dy >= -1.0D && dy <= 2.0D && dz >= -1.0D && dz <= 2.0D;
        if (inside) {
            return;
        }

        BlockHitResult fixed = new BlockHitResult(Vec3.atCenterOf(pos), hit.getDirection(), pos, hit.isInside());
        ItemStack stack = this.player.getItemInHand(packet.getHand());
        this.player.gameMode.useItemOn(this.player, this.player.level(), stack, packet.getHand(), fixed);
        this.player.connection.send(new ClientboundBlockChangedAckPacket(packet.getSequence()));
        ci.cancel();
    }
}
