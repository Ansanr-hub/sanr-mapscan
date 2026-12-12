package com.ansanr.mapscan;

import com.ansanr.mapscan.SanrCornerState;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screens.Screen;
import xaero.map.gui.IRightClickableElement;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

/** Xaero 右键菜单里的一项：把鼠标所在坐标记为扫描角点。 */
public final class SanrCornerOption extends RightClickOption {

    private final int blockX;
    private final int blockZ;

    public SanrCornerOption(IRightClickableElement target, int blockX, int blockZ) {
        super("\u00A7a\u8bbe\u7f6e\u626b\u63cf\u89d2\u70b9", 0xFFFF55, target);
        this.blockX = blockX;
        this.blockZ = blockZ;
    }

    @Override
    public void onAction(Screen screen) {
        SanrCornerState.pick(this.blockX, this.blockZ);
    }
}
