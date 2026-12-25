package com.seuusuario.handsonvinery;

import net.minecraft.block.BlockState;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Recipe;
import net.minecraft.recipe.RecipeType;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;
import net.satisfy.vinery.core.registry.RecipeTypesRegistry;

/** Slots conferidos no bytecode do Vinery 1.4.41: 0 fruta, 1 mosto, 2 garrafa, 3 saída. */
public final class ApplePressAdapter {
    public static final Identifier ID = new Identifier("vinery", "apple_press");
    public static final int SLOT_INPUT = 0;
    public static final int SLOT_MASH = 1;
    public static final int SLOT_BOTTLE = 2;
    public static final int SLOT_OUTPUT = 3;

    private ApplePressAdapter() {}

    public static boolean isPress(BlockState state) {
        return Registries.BLOCK.getId(state.getBlock()).equals(ID);
    }

    public static BlockPos resolveBasePos(BlockState state, BlockPos pos) {
        return state.get(ApplePressBlock.HALF) == DoubleBlockHalf.UPPER ? pos.down() : pos;
    }

    public static boolean canInsert(World world, ApplePressZone zone, ItemStack stack) {
        return switch (zone) {
            case INPUT -> matches(world, RecipeTypesRegistry.APPLE_PRESS_MASHING_RECIPE_TYPE.get(), stack);
            case MASH -> matches(world, RecipeTypesRegistry.APPLE_PRESS_FERMENTING_RECIPE_TYPE.get(), stack);
            case BOTTLE -> VineryBarrelAdapter.isWineBottle(stack);
            case OUTPUT, CRANK -> false;
        };
    }

    private static boolean matches(World world, RecipeType<?> type, ItemStack stack) {
        for (Recipe<?> recipe : world.getRecipeManager().values()) {
            if (recipe.getType() == type && recipe.getIngredients().stream().anyMatch(i -> i.test(stack))) return true;
        }
        return false;
    }
}
