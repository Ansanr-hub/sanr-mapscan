package com.ansanr.mapscan.mixin.client;

import com.ansanr.mapscan.client.XaeroBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 绕过 Xaero 的"区域过期"判定：
 *  - 缓存哈希永远返回当前设置值（外部写入的区域文件因此不会被判为过期重建）
 *  - 洞穴起点永远视为不过期
 */
@Mixin(targets = "xaero.map.region.MapRegion")
public abstract class XaeroRegionMixin {

    @Unique
    @Inject(method = "getCacheHashCode", at = @At("RETURN"), cancellable = true, require = 0)
    private void sanr$forceHash(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(XaeroBridge.regionCacheHash());
    }

    @Unique
    @Inject(method = "caveStartOutdated", at = @At("HEAD"), cancellable = true, require = 0)
    private void sanr$forceCaveStart(int upToDate, int depth, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(Boolean.FALSE);
    }
}
