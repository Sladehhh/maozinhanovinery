package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.HandsOnVineryClient;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Quem estiver em cima de uma estação aberta não é desenhado, para não tampar a visão. */
@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideAboveStation(Entity entity, Frustum frustum, double x, double y, double z,
                                                CallbackInfoReturnable<Boolean> cir) {
        if (HandsOnVineryClient.hidesEntity(entity)) cir.setReturnValue(false);
    }
}
