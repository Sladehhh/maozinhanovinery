package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/** Vista 3/4 da prensa (2 blocos de altura). */
public record PressCameraController(BlockPos pos, Direction facing) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return StationGeometry.local(pos, facing, 1.65, 2.50, 3.00);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, facing, 0.5, 0.65, 0.1);
    }

    @Override
    public double fov() {
        return 56.0;
    }
}
