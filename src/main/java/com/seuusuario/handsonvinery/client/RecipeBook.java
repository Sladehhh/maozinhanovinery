package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Ingredient;
import net.minecraft.recipe.Recipe;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;
import net.satisfy.vinery.core.recipe.ApplePressFermentingRecipe;
import net.satisfy.vinery.core.recipe.ApplePressMashingRecipe;
import net.satisfy.vinery.core.recipe.FermentationBarrelRecipe;
import net.satisfy.vinery.core.util.JuiceUtil;
import net.satisfy.vinery.platform.PlatformHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Livro de receitas: o mesmo livro do Hands-On Delight, com a grade de 3 × 4 à esquerda,
 * a receita escolhida à direita e um botão que coloca os ingredientes na estação.
 */
final class RecipeBook {
    private static final Identifier COVER = new Identifier("handsonvinery", "textures/entity/recipe_book.png");
    private static final Identifier PAPER = new Identifier("handsonvinery", "textures/entity/recipe_book_paper.png");
    private static final int INK = 0xFF4A3218;
    private static final int WELL = 0x1E5A3C18;
    private static final int WELL_READY = 0x7060A030;
    private static final int WELL_PICKED = 0xFF8A5A2B;
    private static final int PER_PAGE = 12;
    private static final float OPEN_TIME = 0.31f;

    /** Ficam lembrados enquanto o jogo estiver aberto. */
    private static boolean open;
    private static boolean onlyReady;
    private static final Map<String, ItemStack> JUICES = new HashMap<>();

    /** Um ingrediente: item comum, mosto/fruta da prensa, suco ou garrafa vazia. */
    private record Need(Ingredient ingredient, Ingredient before, String juice, int amount, boolean bottle) {}

    private record Entry(ItemStack output, List<Need> needs) {}

    /** O que falta e os slots do inventário a enviar. */
    private record Plan(boolean[] have, List<Integer> slots) {
        boolean ready() {
            for (boolean b : have) {
                if (!b) return false;
            }
            return true;
        }
    }

    private final RecipeBookModel model = new RecipeBookModel();
    private final OpenStation station;
    private final IntConsumer insert;
    private List<Entry> entries;
    private Entry picked;
    private int page;
    private float openness = open ? 1 : 0;
    private long lastFrame = System.nanoTime();
    // posição na tela, recalculada a cada quadro
    private float scale = 1, centerX, centerY, closedX, closedY, closedUnit = 4;
    private ItemStack tooltip = ItemStack.EMPTY;
    private Text tooltipText;

    RecipeBook(OpenStation station, IntConsumer insert) {
        this.station = station;
        this.insert = insert;
    }

    private static MinecraftClient client() {
        return MinecraftClient.getInstance();
    }

    // ---------------------------------------------------------------- receitas

    private List<Entry> entries() {
        if (entries != null) return entries;
        entries = new ArrayList<>();
        var world = client().world;
        var registries = world.getRegistryManager();
        List<ApplePressMashingRecipe> mashing = new ArrayList<>();
        List<ApplePressFermentingRecipe> fermenting = new ArrayList<>();
        for (Recipe<?> recipe : world.getRecipeManager().values()) {
            if (station.barrel && recipe instanceof FermentationBarrelRecipe barrel) {
                List<Need> needs = new ArrayList<>();
                for (Ingredient ingredient : barrel.getIngredients()) {
                    if (!ingredient.isEmpty()) needs.add(new Need(ingredient, null, null, 0, false));
                }
                if (barrel.getJuiceAmount() > 0) {
                    needs.add(new Need(null, null, barrel.getJuiceType(), barrel.getJuiceAmount(), false));
                }
                if (barrel.isWineBottleRequired()) needs.add(new Need(null, null, null, 0, true));
                entries.add(new Entry(barrel.getOutput(registries), needs));
            } else if (!station.barrel && recipe instanceof ApplePressMashingRecipe mash) {
                mashing.add(mash);
            } else if (!station.barrel && recipe instanceof ApplePressFermentingRecipe ferment) {
                fermenting.add(ferment);
            }
        }
        List<ApplePressMashingRecipe> used = new ArrayList<>();
        for (ApplePressFermentingRecipe ferment : fermenting) {
            if (ferment.getIngredients().isEmpty()) continue;
            Ingredient mash = ferment.getIngredients().get(0);
            Ingredient fruit = null;
            for (ApplePressMashingRecipe recipe : mashing) {
                if (!recipe.getIngredients().isEmpty() && mash.test(recipe.getOutput(registries))) {
                    fruit = recipe.getIngredients().get(0);
                    used.add(recipe);
                    break;
                }
            }
            List<Need> needs = new ArrayList<>();
            needs.add(new Need(mash, fruit, null, 0, false));
            if (ferment.requiresBottle()) needs.add(new Need(null, null, null, 0, true));
            entries.add(new Entry(ferment.getOutput(registries), needs));
        }
        for (ApplePressMashingRecipe recipe : mashing) {
            if (!used.contains(recipe) && !recipe.getIngredients().isEmpty()) {
                entries.add(new Entry(recipe.getOutput(registries),
                        List.of(new Need(recipe.getIngredients().get(0), null, null, 0, false))));
            }
        }
        entries.sort(Comparator.comparing(e -> e.output().getName().getString()));
        if (picked == null && !entries.isEmpty()) picked = entries.get(0);
        return entries;
    }

    private static int find(int[] counts, Ingredient ingredient) {
        var inventory = client().player.getInventory();
        for (int i = 0; i < 36; i++) {
            if (counts[i] > 0 && ingredient.test(inventory.getStack(i))) {
                counts[i]--;
                return i;
            }
        }
        return -1;
    }

    /** Vê, com o que há no inventário e na estação, o que falta para a receita. */
    private Plan plan(Entry entry) {
        var inventory = client().player.getInventory();
        int[] counts = new int[36];
        for (int i = 0; i < 36; i++) counts[i] = inventory.getStack(i).getCount();
        List<ItemStack> items = HandsOnVineryClient.items(station);
        boolean[] have = new boolean[entry.needs().size()];
        List<Integer> slots = new ArrayList<>();
        if (items == null) return new Plan(have, slots);
        boolean[] usedSlot = new boolean[items.size()];
        boolean juiceComing = false;

        for (int n = 0; n < have.length; n++) {
            Need need = entry.needs().get(n);
            if (need.ingredient() != null) {
                int last = station.barrel ? 3 : 1; // ingredientes do barril, ou o mosto da prensa
                for (int s = 1; s <= last && !have[n]; s++) {
                    if (!usedSlot[s] && need.ingredient().test(items.get(s))) {
                        usedSlot[s] = true;
                        have[n] = true;
                    }
                }
                if (!have[n] && need.before() != null && need.before().test(items.get(0))) have[n] = true;
                if (!have[n]) {
                    int slot = find(counts, need.ingredient());
                    if (slot < 0 && need.before() != null) slot = find(counts, need.before());
                    if (slot >= 0) {
                        slots.add(slot);
                        have[n] = true;
                    }
                }
            } else if (need.juice() != null) {
                var snapshot = HandsOnVineryClient.BARRELS.get(station.pos);
                int fluid = snapshot == null ? 0 : snapshot.state().fluid();
                if (fluid > 0 && !need.juice().equals(snapshot.state().juice())) continue; // outro suco no barril
                int step = Math.max(1, PlatformHelper.getMaxFluidIncrease());
                ItemStack queued = items.get(0);
                if (JuiceUtil.isJuice(queued) && need.juice().equals(JuiceUtil.getJuiceType(queued))) {
                    fluid += queued.getCount() * step;
                }
                int bottles = Math.max(0, (need.amount() - fluid + step - 1) / step);
                for (int i = 0; i < 36 && bottles > 0; i++) {
                    ItemStack stack = inventory.getStack(i);
                    while (bottles > 0 && counts[i] > 0 && JuiceUtil.isJuice(stack)
                            && need.juice().equals(JuiceUtil.getJuiceType(stack))) {
                        counts[i]--;
                        slots.add(i);
                        bottles--;
                        juiceComing = true;
                    }
                }
                have[n] = bottles == 0;
            } else {
                // o barril devolve uma garrafa vazia ao consumir o suco
                have[n] = !items.get(station.barrel ? 4 : 2).isEmpty() || juiceComing;
                var inv = client().player.getInventory();
                for (int i = 0; i < 36 && !have[n]; i++) {
                    if (counts[i] > 0 && VineryBarrelAdapter.isWineBottle(inv.getStack(i))) {
                        counts[i]--;
                        slots.add(i);
                        have[n] = true;
                    }
                }
            }
        }
        return new Plan(have, slots);
    }

    /** Ícone de um ingrediente, alternando entre as opções. */
    private static ItemStack icon(Need need) {
        // procurar o suco percorre todos os itens do jogo, então o resultado é guardado
        if (need.juice() != null) return JUICES.computeIfAbsent(need.juice(), VineryBarrelAdapter::juiceFor);
        Ingredient ingredient = need.before() != null ? need.before() : need.ingredient();
        if (ingredient == null) {
            return new ItemStack(net.minecraft.registry.Registries.ITEM.get(VineryBarrelAdapter.WINE_BOTTLE));
        }
        ItemStack[] options = ingredient.getMatchingStacks();
        return options.length == 0 ? ItemStack.EMPTY
                : options[(int) (System.nanoTime() / 1_000_000_000L % options.length)];
    }

    // ---------------------------------------------------------------- tela

    private void layout(int width, int height) {
        int room = height - 88; // acima do inventário
        scale = MathHelper.clamp(Math.min((room - 12) / 122f, (width - 16) / 156f), 0.7f, 2.5f);
        centerX = width / 2f;
        centerY = Math.max(room / 2f + 2, 61 * scale + 2);
        closedUnit = MathHelper.clamp(height / 60f, 3.5f, 7f);
        closedX = 8 + closedUnit * 3.2f;
        closedY = height * 0.4f;
    }

    private boolean overClosed(double x, double y) {
        return Math.abs(x - closedX) <= closedUnit * 3.4 && Math.abs(y - closedY) <= closedUnit * 5.2;
    }

    /** O cursor está sobre o livro? Então a estação atrás não reage. */
    boolean contains(double x, double y) {
        if (!open) return overClosed(x, y);
        return Math.abs(x - centerX) <= 78 * scale && Math.abs(y - centerY) <= 61 * scale;
    }

    private void toggle() {
        open = !open;
        client().player.playSound(SoundEvents.ITEM_BOOK_PAGE_TURN, 1f, open ? 1f : 0.8f);
    }

    private void turn(int direction) {
        int pages = Math.max(1, (shown().size() + PER_PAGE - 1) / PER_PAGE);
        int next = MathHelper.clamp(page + direction, 0, pages - 1);
        if (next != page) {
            page = next;
            client().player.playSound(SoundEvents.ITEM_BOOK_PAGE_TURN, 0.8f, 1.1f);
        }
    }

    private List<Entry> shown() {
        if (!onlyReady) return entries();
        return entries().stream().filter(e -> plan(e).ready()).toList();
    }

    void scroll(double amount) {
        if (open && amount != 0) turn(amount > 0 ? -1 : 1);
    }

    /** Verdadeiro se o clique era do livro. */
    boolean click(double x, double y) {
        if (!contains(x, y)) return false;
        if (!open) {
            toggle();
            return true;
        }
        double ux = (x - centerX) / scale, uy = (y - centerY) / scale + 48;
        if (ux > 62 && uy < 8) { // fita no canto: fecha
            toggle();
        } else if (ux < 0) { // página esquerda
            double gx = ux + 72 - 7, gy = uy - 5;
            int column = MathHelper.floor(gx / 18), row = MathHelper.floor(gy / 18);
            List<Entry> list = shown();
            int index = page * PER_PAGE + row * 3 + column;
            if (column >= 0 && column < 3 && row >= 0 && row < 4 && index < list.size()) {
                picked = list.get(index);
                client().player.playSound(SoundEvents.ITEM_BOOK_PAGE_TURN, 0.5f, 1.4f);
            } else if (uy >= 79) {
                turn(ux + 72 < 36 ? -1 : 1);
            }
        } else if (uy >= 78) { // rodapé da página direita
            if (ux < 16) {
                onlyReady = !onlyReady;
                page = 0;
            } else if (picked != null) {
                Plan plan = plan(picked);
                if (plan.ready()) plan.slots().forEach(insert::accept);
            }
        }
        return true;
    }

    void render(DrawContext context, TextRenderer font, int width, int height, int mouseX, int mouseY) {
        layout(width, height);
        long now = System.nanoTime();
        float step = Math.min(0.1f, (now - lastFrame) / 1.0e9f) / OPEN_TIME;
        lastFrame = now;
        openness = MathHelper.clamp(openness + (open ? step : -step), 0, 1);
        tooltip = ItemStack.EMPTY;
        tooltipText = null;

        float eased = openness * openness * (3 - 2 * openness);
        renderModel(context, eased);
        if (openness >= 1) renderPages(context, font, mouseX, mouseY);
        else if (!open && overClosed(mouseX, mouseY)) tooltipText = Text.translatable("handsonvinery.book");

        if (tooltipText != null) context.drawTooltip(font, tooltipText, mouseX, mouseY);
        else if (!tooltip.isEmpty()) context.drawItemTooltip(font, tooltip, mouseX, mouseY);
    }

    /** O livro 3D: fechado mostra a capa; abrindo, gira e se desdobra. */
    private void renderModel(DrawContext context, float t) {
        float unit = MathHelper.lerp(t, closedUnit, 12 * scale); // pixels por unidade do modelo
        MatrixStack matrices = context.getMatrices();
        matrices.push();
        matrices.translate(MathHelper.lerp(t, closedX, centerX), MathHelper.lerp(t, closedY, centerY), 100);
        matrices.scale(unit * 16, unit * 16, unit * 16);
        matrices.translate((1 - t) * 3 / 16f, 0, 0);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(90 * t + (1 - t) * -12));
        DiffuseLighting.disableGuiDepthLighting();
        model.render(matrices, context.getVertexConsumers().getBuffer(RenderLayer.getEntityCutoutNoCull(COVER)),
                t * MathHelper.HALF_PI);
        context.draw();
        DiffuseLighting.enableGuiDepthLighting();
        matrices.pop();
    }

    private static void paper(DrawContext context, int x, int u, int v, int width, int height, int y) {
        context.drawTexture(PAPER, x, y, u, v, width, height, 128, 128);
    }

    private void renderPages(DrawContext context, TextRenderer font, int mouseX, int mouseY) {
        MatrixStack matrices = context.getMatrices();
        double ux = (mouseX - centerX) / scale, uy = (mouseY - centerY) / scale + 48;
        matrices.push();
        matrices.translate(centerX, centerY - 48 * scale, 200); // z acima do modelo, abaixo das dicas
        matrices.scale(scale, scale, 1);
        paper(context, -72, 0, 0, 72, 96, 0);
        paper(context, 0, 0, 0, 72, 96, 0);
        context.fill(-1, 0, 1, 96, 0x40503010); // vinco
        paper(context, 63, 80, 0, 6, 13, -3);   // fita

        List<Entry> list = shown();
        int pages = Math.max(1, (list.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.min(page, pages - 1);
        for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < list.size(); i++) {
            Entry entry = list.get(page * PER_PAGE + i);
            int x = -72 + 7 + i % 3 * 18, y = 5 + i / 3 * 18;
            if (entry == picked) context.fill(x - 1, y - 1, x + 18, y + 18, WELL_PICKED);
            context.fill(x, y, x + 17, y + 17, plan(entry).ready() ? WELL_READY : WELL);
            context.drawItem(entry.output(), x, y);
            if (ux >= x && ux < x + 17 && uy >= y && uy < y + 17) tooltip = entry.output();
        }
        if (page > 0) context.drawText(font, "<", -65, 82, INK, false);
        if (page < pages - 1) context.drawText(font, ">", -12, 82, INK, false);
        String number = (page + 1) + "/" + pages;
        context.drawText(font, number, -36 - font.getWidth(number) / 2, 82, INK, false);

        if (picked != null) renderPicked(context, font, ux, uy);
        context.fill(4, 80, 15, 91, onlyReady ? WELL_PICKED : WELL);
        context.drawText(font, "✔", 6, 82, onlyReady ? 0xFFFFFFFF : INK, false);
        if (ux >= 4 && ux < 15 && uy >= 80 && uy < 91) {
            tooltipText = Text.translatable("handsonvinery.book.only_ready");
        }
        matrices.pop();
    }

    private void renderPicked(DrawContext context, TextRenderer font, double ux, double uy) {
        Plan plan = plan(picked);
        context.drawItem(picked.output(), 28, 5);
        if (ux >= 28 && ux < 44 && uy >= 5 && uy < 21) tooltip = picked.output();

        List<OrderedText> lines = font.wrapLines(picked.output().getName(), 64);
        int y = 24;
        for (int i = 0; i < Math.min(2, lines.size()); i++, y += 9) {
            context.drawText(font, lines.get(i), 36 - font.getWidth(lines.get(i)) / 2, y, INK, false);
        }
        context.fill(10, 44, 62, 45, 0x405A3C18);

        for (int n = 0; n < picked.needs().size() && n < 8; n++) {
            Need need = picked.needs().get(n);
            int x = 3 + n % 4 * 17, top = 48 + n / 4 * 16;
            ItemStack stack = icon(need);
            context.fill(x, top, x + 16, top + 16, plan.have()[n] ? WELL_READY : 0x40A03020);
            context.drawItem(stack, x, top);
            if (need.juice() != null) {
                int step = Math.max(1, PlatformHelper.getMaxFluidIncrease());
                context.getMatrices().push();
                context.getMatrices().translate(0, 0, 200);
                context.drawText(font, "" + (need.amount() + step - 1) / step, x + 11, top + 9, 0xFFFFFFFF, true);
                context.getMatrices().pop();
            }
            if (ux >= x && ux < x + 16 && uy >= top && uy < top + 16) tooltip = stack;
        }

        boolean ready = plan.ready();
        context.fill(18, 80, 68, 92, ready ? 0xFF6E8B3A : WELL);
        Text button = Text.translatable(ready ? "handsonvinery.book.place" : "handsonvinery.book.missing");
        context.drawText(font, button, 43 - font.getWidth(button) / 2, 82, ready ? 0xFFFFFFFF : INK, false);
    }
}
