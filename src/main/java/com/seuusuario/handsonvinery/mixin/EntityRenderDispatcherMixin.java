package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.HandsOnVineryClient;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Quem estiver em cima ou na frente de uma estação aberta não é desenhado. */
@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideAboveStation(Entity entity, Frustum frustum, double x, double y, double z,
                                                CallbackInfoReturnable<Boolean> cir) {
        if (HandsOnVineryClient.hidesEntity(entity)) cir.setReturnValue(false);
    }

    /** Também no desenho em si, que outros mods chamam sem passar pelo teste acima. */
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$skip(Entity entity, double x, double y, double z, float yaw, float tickDelta,
                                    MatrixStack matrices, VertexConsumerProvider consumers, int light,
                                    CallbackInfo ci) {
        if (HandsOnVineryClient.hidesEntity(entity)) ci.cancel();
    }
}
