package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public record BarrelCameraController(BlockPos pos, Direction facing) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return StationGeometry.local(pos, facing, 0.5, 0.95, 2.05);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, facing, 0.5, 0.42, 0.5);
    }

    @Override
    public double fov() {
        return 54.0;
    }
}
