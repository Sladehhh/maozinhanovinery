package com.seuusuario.handsonvinery;

import net.minecraft.block.BlockState;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Recipe;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;
import net.satisfy.vinery.core.registry.RecipeTypesRegistry;
import net.satisfy.vinery.core.util.JuiceUtil;
import net.satisfy.vinery.platform.PlatformHelper;

/** Slots conferidos no bytecode do Vinery 1.4.41: 0 suco, 1-3 ingredientes, 4 garrafa, 5 saída. */
public final class VineryBarrelAdapter {
    public static final Identifier ID = new Identifier("vinery", "fermentation_barrel");
    public static final Identifier WINE_BOTTLE = new Identifier("vinery", "wine_bottle");
    public static final int SLOT_JUICE = 0;
    public static final int SLOT_BOTTLE = 4;
    public static final int SLOT_OUTPUT = 5;

    private VineryBarrelAdapter() {}

    public static boolean isBarrel(BlockState state) {
        return Registries.BLOCK.getId(state.getBlock()).equals(ID);
    }

    public static boolean isWineBottle(ItemStack stack) {
        return Registries.ITEM.getId(stack.getItem()).equals(WINE_BOTTLE);
    }

    /** Ingredientes em garrafa se dissolvem na bebida. */
    public static boolean isBottle(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (JuiceUtil.isJuice(stack)) return true;
        String path = Registries.ITEM.getId(stack.getItem()).getPath();
        return path.contains("bottle") || path.contains("juice") || path.contains("wine")
                || path.contains("cider") || path.contains("mead") || path.equals("potion");
    }

    /** O item de suco que produz este tipo de líquido, preferindo o do Vinery. */
    public static ItemStack juiceFor(String type) {
        ItemStack found = ItemStack.EMPTY;
        for (Item item : Registries.ITEM) {
            ItemStack stack = new ItemStack(item);
            if (!JuiceUtil.isJuice(stack) || !type.equals(JuiceUtil.getJuiceType(stack))) continue;
            if (Registries.ITEM.getId(item).getNamespace().equals("vinery")) return stack;
            found = stack;
        }
        return found;
    }

    public static boolean canInsert(World world, Inventory inv, BarrelZone zone, ItemStack stack,
                                    VineryBarrelStateReader.State state) {
        return switch (zone) {
            case JUICE_INPUT -> {
                if (!JuiceUtil.isJuice(stack)) yield false;
                String type = JuiceUtil.getJuiceType(stack);
                if (state.fluid() > 0 && !state.juice().equals(type)) yield false;
                // não aceita suco que o barril não teria espaço para consumir
                int queued = inv.getStack(SLOT_JUICE).getCount() * PlatformHelper.getMaxFluidIncrease();
                yield state.fluid() + queued + PlatformHelper.getMaxFluidIncrease() <= PlatformHelper.getMaxFluidLevel();
            }
            case INGREDIENT_1, INGREDIENT_2, INGREDIENT_3 -> {
                for (Recipe<?> recipe : world.getRecipeManager().values()) {
                    if (recipe.getType() == RecipeTypesRegistry.FERMENTATION_BARREL_RECIPE_TYPE.get()
                            && recipe.getIngredients().stream().anyMatch(i -> i.test(stack))) yield true;
                }
                yield false;
            }
            case WINE_BOTTLE -> isWineBottle(stack);
            case OUTPUT_WINE -> false;
        };
    }
}
