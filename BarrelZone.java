package com.seuusuario.handsonvinery;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;

public enum BarrelZone {
    JUICE_INPUT(VineryBarrelAdapter.SLOT_JUICE, 0.20, 0.32),
    INGREDIENT_1(1, 0.20, 0.72),
    INGREDIENT_2(2, 0.50, 0.72),
    INGREDIENT_3(3, 0.80, 0.72),
    WINE_BOTTLE(VineryBarrelAdapter.SLOT_BOTTLE, 0.50, 0.32),
    OUTPUT_WINE(VineryBarrelAdapter.SLOT_OUTPUT, 0.80, 0.32);

    public final int slot;
    public final double u;
    public final double y;

    BarrelZone(int slot, double u, double y) {
        this.slot = slot;
        this.u = u;
        this.y = y;
    }

    public Box box(BlockPos pos, Direction facing) {
        return StationGeometry.box(pos, facing, u - 0.13, y - 0.14, 0.50, u + 0.13, y + 0.14, 0.58);
    }

    public String key() {
        return "handsonvinery.zone." + name().toLowerCase(java.util.Locale.ROOT);
    }
}
