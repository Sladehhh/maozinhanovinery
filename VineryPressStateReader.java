package com.seuusuario.handsonvinery;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.satisfy.vinery.platform.PlatformHelper;

/** Chaves NBT do Vinery 1.4.41. Os contadores crescem 1 por chamada do ticker. */
public final class VineryPressStateReader {
    public record State(int progress1, int max1, int progress2, int max2) {}

    private VineryPressStateReader() {}

    public static State read(BlockEntity be) {
        NbtCompound nbt = be.createNbt();
        return new State(nbt.getInt("apple_press.progress1"), PlatformHelper.getApplePressMashingTime(),
                nbt.getInt("apple_press.progress2"), PlatformHelper.getApplePressFermentationTime());
    }
}
