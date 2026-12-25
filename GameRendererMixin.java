package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.StationCameraManager;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Inject(method = "renderHand", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideHand(MatrixStack matrices, Camera camera, float tickDelta, CallbackInfo ci) {
        if (StationCameraManager.isActive()) ci.cancel();
    }

    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void handsonvinery$fov(Camera camera, float tickDelta, boolean changingFov, CallbackInfoReturnable<Double> cir) {
        if (StationCameraManager.isActive()) cir.setReturnValue(StationCameraManager.fov(cir.getReturnValue()));
    }
}
