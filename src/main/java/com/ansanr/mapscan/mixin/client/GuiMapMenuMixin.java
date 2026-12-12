package com.ansanr.mapscan.mixin.client;

import com.ansanr.mapscan.SanrCornerOption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import xaero.map.gui.IRightClickableElement;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import java.lang.reflect.Field;
import java.util.ArrayList;

/** 在 Xaero 世界地图的右键菜单里追加「设置扫描角点」。坐标用反射读，避免 @Shadow 硬失败。 */
@Mixin(targets = "xaero.map.gui.GuiMap")
public abstract class GuiMapMenuMixin {

    @Unique
    private static Field sanr$fieldX;
    @Unique
    private static Field sanr$fieldZ;

    @Unique
    @Inject(method = "getRightClickOptions", at = @At("RETURN"), require = 0)
    private void sanr$appendOption(CallbackInfoReturnable<ArrayList<RightClickOption>> cir) {
        ArrayList<RightClickOption> options = cir.getReturnValue();
        if (options == null) {
            return;
        }
        int x = 0;
        int z = 0;
        try {
            Object self = this;
            if (sanr$fieldX == null) {
                sanr$fieldX = self.getClass().getDeclaredField("mouseBlockPosX");
                sanr$fieldX.setAccessible(true);
                sanr$fieldZ = self.getClass().getDeclaredField("mouseBlockPosZ");
                sanr$fieldZ.setAccessible(true);
            }
            x = sanr$fieldX.getInt(self);
            z = sanr$fieldZ.getInt(self);
        } catch (Throwable ignored) {
            return;
        }
        options.add(new SanrCornerOption((IRightClickableElement) (Object) this, x, z));
    }
}
