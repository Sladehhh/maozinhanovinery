package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/**
 * Teleobjetiva de frente, pela direita e de cima, no estilo do Hands-On Delight.
 * room &lt; 1 aproxima a câmera (há uma parede) e abre o ângulo para manter o enquadramento.
 */
public record BarrelCameraController(BlockPos pos, Direction view, double room) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return target().lerp(StationGeometry.local(pos, view, 1.37, 3.15, 2.2), room);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, view, 0.57, 0.36, 0.1);
    }

    @Override
    public double fov() {
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(30.0 / 2)) / room));
    }
}
