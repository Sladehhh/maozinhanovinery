package com.seuusuario.handsonvinery;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.satisfy.vinery.platform.PlatformHelper;

/** Chaves NBT do Vinery 1.4.41. FermentationTime cresce de 0 até o total configurado. */
public final class VineryBarrelStateReader {
    public record State(int fluid, int maxFluid, String juice, int time, int maxTime) {}

    private VineryBarrelStateReader() {}

    public static State read(BlockEntity be) {
        NbtCompound nbt = be.createNbt();
        return new State(nbt.getInt("FluidLevel"), PlatformHelper.getMaxFluidLevel(), nbt.getString("JuiceType"),
                nbt.getInt("FermentationTime"), PlatformHelper.getTotalFermentationTime());
    }
}
