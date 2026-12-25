package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public record PressCameraController(BlockPos pos, Direction view) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return StationGeometry.local(pos, view, 0.5, 2.10, 2.05);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, view, 0.5, 0.60, 0.0);
    }

    @Override
    public double fov() {
        return 64.0;
    }
}
