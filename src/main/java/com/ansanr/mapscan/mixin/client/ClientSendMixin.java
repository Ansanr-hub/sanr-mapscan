package com.ansanr.mapscan.mixin.client;

import com.ansanr.mapscan.client.PlaceSendLog;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.phys.BlockHitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 记录客户端发出的放置包（含投影/打印机发出的）。 */
@Mixin(ClientPacketListener.class)
public abstract class ClientSendMixin {

    @Unique
    private static final Logger SANR_LOG = LoggerFactory.getLogger("sanr_place_client");

    @Unique
    @Inject(method = "send", at = @At("HEAD"), require = 0)
    private void sanr$logSend(Packet<?> packet, CallbackInfo ci) {
        if (!PlaceSendLog.enabled() || !(packet instanceof ServerboundUseItemOnPacket use)) {
            return;
        }
        BlockHitResult hit = use.getHitResult();
        BlockPos pos = hit.getBlockPos();
        SANR_LOG.info("[PLACE-C] 发出第 {} 个放置包 pos={} face={} 光标=({},{},{}) 手={}",
                PlaceSendLog.next(), pos, hit.getDirection(),
                String.format("%.2f", hit.getLocation().x - pos.getX()),
                String.format("%.2f", hit.getLocation().y - pos.getY()),
                String.format("%.2f", hit.getLocation().z - pos.getZ()),
                use.getHand());
    }
}
