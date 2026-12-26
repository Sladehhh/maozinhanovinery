package com.seuusuario.handsonvinery;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/** Coordenadas locais: u = esquerda→direita de quem olha a frente, y = altura, w = do centro em direção à frente. */
public final class StationGeometry {
    private StationGeometry() {}

    public static Vec3d local(BlockPos pos, Direction facing, double u, double y, double w) {
        Direction right = facing.getOpposite().rotateYClockwise();
        return new Vec3d(
                pos.getX() + 0.5 + right.getOffsetX() * (u - 0.5) + facing.getOffsetX() * w,
                pos.getY() + y,
                pos.getZ() + 0.5 + right.getOffsetZ() * (u - 0.5) + facing.getOffsetZ() * w);
    }

    public static Box box(BlockPos pos, Direction facing, double u0, double y0, double w0, double u1, double y1, double w1) {
        return new Box(local(pos, facing, u0, y0, w0), local(pos, facing, u1, y1, w1));
    }
}
