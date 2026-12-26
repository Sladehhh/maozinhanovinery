package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.StationCameraManager;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow protected abstract void setPos(Vec3d pos);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Shadow public abstract Vec3d getPos();
    @Shadow public abstract float getYaw();
    @Shadow public abstract float getPitch();

    @Inject(method = "update", at = @At("TAIL"))
    private void handsonvinery$focus(BlockView area, Entity entity, boolean thirdPerson, boolean inverseView,
                                     float tickDelta, CallbackInfo ci) {
        StationCameraManager.Pose pose = StationCameraManager.apply(getPos(), getYaw(), getPitch());
        if (pose != null) {
            setRotation(pose.yaw(), pose.pitch());
            setPos(pose.pos());
        }
    }
}
