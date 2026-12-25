package com.seuusuario.handsonvinery.client;

import net.minecraft.util.math.Vec3d;

/** Pose final da câmera para uma estação. */
public interface StationFocus {
    Vec3d cameraPos();
    Vec3d target();
    double fov();

    default float yaw() {
        Vec3d d = target().subtract(cameraPos());
        return (float) Math.toDegrees(Math.atan2(-d.x, d.z));
    }

    default float pitch() {
        Vec3d d = target().subtract(cameraPos());
        return (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
    }
}
