package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public record BarrelCameraController(BlockPos pos, Direction view) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return StationGeometry.local(pos, view, 0.5, 2.55, 0.95);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, view, 0.5, 0.68, 0.06);
    }

    @Override
    public double fov() {
        return 56.0;
    }
}
