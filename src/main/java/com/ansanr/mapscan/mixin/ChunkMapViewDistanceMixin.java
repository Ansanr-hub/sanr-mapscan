package com.ansanr.mapscan.mixin;

import com.ansanr.mapscan.ViewBoost;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 让被扫描的玩家临时拥有更大的区块发送范围（绕过 server view-distance 上限）。 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapViewDistanceMixin {

    @Inject(method = "getPlayerViewDistance", at = @At("RETURN"), cancellable = true, require = 1)
    private void sanr$boostViewDistance(ServerPlayer player, CallbackInfoReturnable<Integer> cir) {
        int boost = ViewBoost.radiusOf(player);
        if (boost > cir.getReturnValue()) {
            cir.setReturnValue(boost);
        }
    }
}
