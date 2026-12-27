package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.StationCameraManager;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Enquanto uma estação está aberta, esconde a mira e tudo o que o jogo desenha embaixo
 * (hotbar, vida, fome, XP), para não ficar por cima do inventário do mod.
 * As mensagens acima da hotbar e o chat continuam aparecendo.
 */
@Mixin(InGameHud.class)
public class InGameHudMixin {
    @Inject(method = {"renderCrosshair", "renderHotbar", "renderStatusBars", "renderExperienceBar",
            "renderMountHealth", "renderMountJumpBar", "renderHeldItemTooltip"},
            at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideHud(CallbackInfo ci) {
        if (StationCameraManager.isActive()) ci.cancel();
    }
}
