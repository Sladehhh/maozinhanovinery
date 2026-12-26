package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.StationCameraManager;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(InGameHud.class)
public class InGameHudMixin {
    @Inject(method = "renderCrosshair", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideCrosshair(DrawContext context, CallbackInfo ci) {
        if (StationCameraManager.isActive()) ci.cancel();
    }
}
