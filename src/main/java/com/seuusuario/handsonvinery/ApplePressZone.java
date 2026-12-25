package com.seuusuario.handsonvinery;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;

public enum ApplePressZone {
    INPUT(ApplePressAdapter.SLOT_INPUT, 0.25, 1.00, 0.33, 0.75, 1.32, 0.46),
    MASH(ApplePressAdapter.SLOT_MASH, 0.25, 0.58, 0.37, 0.75, 0.95, 0.48),
    BOTTLE(ApplePressAdapter.SLOT_BOTTLE, 0.13, 0.08, 0.34, 0.46, 0.44, 0.52),
    OUTPUT(ApplePressAdapter.SLOT_OUTPUT, 0.54, 0.08, 0.34, 0.87, 0.44, 0.52),
    CRANK(-1, 0.14, 1.86, -0.36, 0.86, 2.06, 0.36);

    public final int slot;
    private final double u0, y0, w0, u1, y1, w1;

    ApplePressZone(int slot, double u0, double y0, double w0, double u1, double y1, double w1) {
        this.slot = slot;
        this.u0 = u0;
        this.y0 = y0;
        this.w0 = w0;
        this.u1 = u1;
        this.y1 = y1;
        this.w1 = w1;
    }

    public Box box(BlockPos base, Direction facing) {
        return StationGeometry.box(base, facing, u0, y0, w0, u1, y1, w1);
    }

    public String key() {
        return "handsonvinery.zone." + name().toLowerCase(java.util.Locale.ROOT);
    }
}
