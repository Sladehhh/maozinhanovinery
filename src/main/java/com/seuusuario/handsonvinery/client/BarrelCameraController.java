package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/** open = há ar acima do barril, então dá para olhar dentro dele. */
public record BarrelCameraController(BlockPos pos, Direction facing, boolean open) implements StationFocus {
    @Override
    public Vec3d cameraPos() {
        return open ? StationGeometry.local(pos, facing, 0.5, 2.15, 2.15)
                : StationGeometry.local(pos, facing, 0.5, 0.85, 2.30);
    }

    @Override
    public Vec3d target() {
        return StationGeometry.local(pos, facing, 0.5, open ? 0.45 : 0.20, 0.45);
    }

    @Override
    public double fov() {
        return 54.0;
    }
}
