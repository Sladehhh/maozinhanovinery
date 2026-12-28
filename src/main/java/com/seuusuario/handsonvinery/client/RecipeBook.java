package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.StationGeometry;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.fabricmc.loader.api.FabricLoader;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private static final float TURN_TIME = 0.34f;

    /** Ficam lembrados enquanto o jogo estiver aberto. */
    private static boolean open;
    private static boolean onlyReady;
    private static final Map<String, ItemStack> JUICES = new HashMap<>();
    /** Onde o jogador deixou o livro (fração da tela), ou negativo para a posição automática. */
    private static float savedX = -1, savedY = -1;
    private static boolean loaded;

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
    /** Folha virando: 1 para frente, -1 para trás, 0 parada. */
    private int flip;
    private float flipTime;
    private int flipFrom;
    private float shownPick = 1;
    private long placedAt;
    private boolean placed;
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

    private boolean laidOut;
    /** Arraste: começou sobre o livro, já se mexeu, e a distância até o centro. */
    private boolean pressed, dragging;
    private double pressX, pressY, gripX, gripY;
    private int screenWidth = 1, screenHeight = 1;
    /** Balanço ao passar o mouse. */
    private float hover;
    private long wiggle;
    private boolean wasOver;
    /** Sobe e desce devagar, como se flutuasse (em pixels da tela). */
    private float bob;

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("handsonvinery_book.txt");
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        try {
            if (!Files.exists(file())) return;
            String[] parts = Files.readString(file()).trim().split(" ");
            if (parts.length == 2) {
                savedX = Float.parseFloat(parts[0]);
                savedY = Float.parseFloat(parts[1]);
            }
        } catch (IOException | NumberFormatException e) {
            savedX = savedY = -1; // arquivo ilegível: volta para a posição automática
        }
    }

    private static void save() {
        try {
            Files.writeString(file(), savedX + " " + savedY);
        } catch (IOException e) {
            System.err.println("[handsonvinery] Não foi possível salvar a posição do livro: " + e.getMessage());
        }
    }

    /** Põe o livro ao lado esquerdo da estação, sem tampá-la (acompanha a câmera com suavidade). */
    private void layout(int width, int height, float seconds) {
        double left = width / 2.0, top = height, bottom = 0;
        for (int i = 0; i < 8; i++) {
            double[] at = StationCameraManager.projectToScreen(StationGeometry.local(station.pos, station.view,
                    i & 1, (i >> 1 & 1) * (station.barrel ? 1.0 : 1.6), (i >> 2 & 1) - 0.5));
            if (at == null) continue;
            left = Math.min(left, at[0]);
            top = Math.min(top, at[1]);
            bottom = Math.max(bottom, at[1]);
        }
        double middle = bottom > top ? (top + bottom) / 2 : height * 0.4;

        load();
        screenWidth = width;
        screenHeight = height;
        // proporção do Hands-On Delight: aberto, o livro tem cerca de um terço da altura da tela
        float targetScale = (float) MathHelper.clamp(Math.min(height * 0.0027, (left - 8) / 152), 0.65, 2.0);
        boolean custom = savedX >= 0;
        // sempre à esquerda: a borda direita não passa do começo da estação
        float edge = (float) left - 2;
        float half = 76 * targetScale;
        float targetX = custom ? savedX * width : edge - 2 - half;
        targetX = MathHelper.clamp(targetX, half + 3, Math.max(half + 3, edge - half));
        float limit = height - 3 - 61 * targetScale;
        if (targetX + half > width / 2f - 86) limit -= 82; // não cobrir o inventário
        float targetY = custom ? savedY * height : (float) middle;
        targetY = Math.max(61 * targetScale + 3, Math.min(targetY, limit));

        float blend = laidOut && !dragging ? Math.min(1, seconds * 14) : 1;
        laidOut = true;
        scale += (targetScale - scale) * blend;
        centerX += (targetX - centerX) * blend;
        centerY += (targetY - centerY) * blend;

        closedUnit = MathHelper.clamp(height / 60f, 3.5f, 7f);
        float closedHalf = closedUnit * 3.6f;
        float x = custom ? savedX * width : (float) left - closedUnit * 5;
        closedX = MathHelper.clamp(x, closedHalf, Math.max(closedHalf, edge - closedHalf));
        float y = custom ? savedY * height : (float) middle;
        closedY = MathHelper.clamp(y, closedUnit * 6, height - closedUnit * 6);
    }

    // ---------------------------------------------------------------- arraste

    /** Começo de um clique no livro. Verdadeiro se era nele. */
    boolean press(double x, double y) {
        if (!contains(x, y)) return false;
        pressed = true;
        dragging = false;
        pressX = x;
        pressY = y;
        gripX = (open ? centerX : closedX) - x;
        gripY = (open ? centerY : closedY) - y;
        return true;
    }

    boolean pressed() {
        return pressed;
    }

    void drag(double x, double y) {
        if (!pressed) return;
        if (!dragging && Math.hypot(x - pressX, y - pressY) <= 3) return;
        dragging = true;
        savedX = (float) MathHelper.clamp((x + gripX) / screenWidth, 0.0, 1.0);
        savedY = (float) MathHelper.clamp((y + gripY) / screenHeight, 0.0, 1.0);
    }

    /** Soltar sem arrastar é um clique; arrastando, guarda a posição onde o livro parou. */
    void release(double x, double y) {
        if (!pressed) return;
        pressed = false;
        if (dragging) {
            dragging = false;
            savedX = (open ? centerX : closedX) / screenWidth;
            savedY = (open ? centerY : closedY) / screenHeight;
            save();
        } else {
            click(x, y);
        }
    }

    private boolean overClosed(double x, double y) {
        return Math.abs(x - closedX) <= closedUnit * 3.4 && Math.abs(y - closedY) <= closedUnit * 5.2;
    }

    /** O cursor está sobre o livro? Então a estação atrás não reage. */
    boolean contains(double x, double y) {
        y -= bob;
        if (!open) return overClosed(x, y);
        return Math.abs(x - centerX) <= 78 * scale && Math.abs(y - centerY) <= 61 * scale;
    }

    void toggle() {
        open = !open;
        flip = 0;
        client().player.playSound(SoundEvents.ITEM_BOOK_PAGE_TURN, 1f, open ? 1f : 0.8f);
    }

    private void turn(int direction) {
        int pages = Math.max(1, (shown().size() + PER_PAGE - 1) / PER_PAGE);
        int next = MathHelper.clamp(page + direction, 0, pages - 1);
        if (next != page) {
            flip = direction > 0 ? 1 : -1; // um novo clique recomeça a folha na hora
            flipFrom = page;
            flipTime = 0;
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
        double ux = (x - centerX) / scale, uy = (y - bob - centerY) / scale + 48;
        if (ux > 60 && uy < 10) { // fita no canto: fecha
            toggle();
        } else if (ux < 0) { // página esquerda
            double gx = ux + 72 - 7, gy = uy - 5;
            int column = MathHelper.floor(gx / 18), row = MathHelper.floor(gy / 18);
            List<Entry> list = shown();
            int index = page * PER_PAGE + row * 3 + column;
            if (column >= 0 && column < 3 && row >= 0 && row < 4 && index < list.size()) {
                if (picked != list.get(index)) {
                    picked = list.get(index);
                    shownPick = 0;
                    placed = false;
                    client().player.playSound(SoundEvents.ITEM_BOOK_PAGE_TURN, 0.5f, 1.4f);
                }
            } else if (uy >= 76) {
                turn(ux + 72 < 36 ? -1 : 1);
            }
        } else if (uy >= 76) { // rodapé da página direita
            if (ux < 17) {
                onlyReady = !onlyReady;
                page = 0;
                flip = 0;
            } else if (picked != null) {
                Plan plan = plan(picked);
                if (plan.ready()) {
                    plan.slots().forEach(insert::accept);
                    placed = true;
                    placedAt = System.nanoTime();
                }
            }
        }
        return true;
    }

    void render(DrawContext context, TextRenderer font, int width, int height, int mouseX, int mouseY) {
        long now = System.nanoTime();
        float seconds = Math.min(0.1f, (now - lastFrame) / 1.0e9f);
        lastFrame = now;
        layout(width, height, seconds);
        openness = MathHelper.clamp(openness + (open ? 1 : -1) * seconds / OPEN_TIME, 0, 1);
        shownPick = Math.min(1, shownPick + seconds / 0.16f);
        if (flip != 0) {
            flipTime += seconds / TURN_TIME;
            if (flipTime >= 1) flip = 0;
        }
        tooltip = ItemStack.EMPTY;
        tooltipText = null;

        // sobe um pouco e balança quando o mouse entra, como os itens da estação
        boolean over = contains(mouseX, mouseY) || dragging;
        if (over && !wasOver) wiggle = now;
        wasOver = over;
        hover = MathHelper.clamp(hover + (over ? 1 : -1) * seconds * 9, 0, 1);
        double since = (now - wiggle) / 1.0e9;
        float angle = (float) (Math.sin(since * 17) * Math.exp(-since * 5)) * (open ? 1.2f : 7f);
        float lift = smooth(hover) * (open ? 2f : 3f);
        float pivotX = open ? centerX : closedX, pivotY = open ? centerY : closedY;
        // flutuação: duas ondas lentas, uma para a altura e outra para a inclinação
        double time = now / 1.0e9;
        bob = (float) Math.sin(time * 2.0) * (open ? 2.2f * scale : closedUnit * 0.55f);
        float sway = (float) Math.sin(time * 1.3) * (open ? 0.8f : 2.5f);
        // aberto, o contorno só aparece na capa (por onde se arrasta), não sobre as páginas
        boolean onCover = !open || dragging || Math.abs(mouseX - centerX) > 72 * scale
                || Math.abs(mouseY - bob - centerY) > 48 * scale;

        MatrixStack matrices = context.getMatrices();
        matrices.push();
        matrices.translate(pivotX, pivotY - lift + bob, 0);
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(angle + sway));
        matrices.translate(-pivotX, -pivotY, 0);
        if (over && onCover && openness == (open ? 1 : 0)) glow(context);
        renderModel(context, smooth(openness));
        if (openness >= 1) renderPages(context, font, over ? mouseX : -999, over ? Math.round(mouseY - bob) : -999);
        matrices.pop();
        if (!open && overClosed(mouseX, mouseY) && !dragging) tooltipText = Text.translatable("handsonvinery.book");

        if (tooltipText != null) context.drawTooltip(font, tooltipText, mouseX, mouseY);
        else if (!tooltip.isEmpty()) context.drawItemTooltip(font, tooltip, mouseX, mouseY);
    }

    /** Contorno claro com borda escura em volta da capa. */
    private void glow(DrawContext context) {
        float halfWidth = open ? 75 * scale : closedUnit * 3.25f;
        float halfHeight = open ? 60 * scale : closedUnit * 5f;
        int x = Math.round(open ? centerX : closedX), y = Math.round(open ? centerY : closedY);
        int w = Math.round(halfWidth), h = Math.round(halfHeight);
        context.getMatrices().push();
        context.getMatrices().translate(0, 0, 5);
        context.fill(x - w - 3, y - h - 3, x + w + 3, y + h + 3, 0xC0201008);
        context.fill(x - w - 2, y - h - 2, x + w + 2, y + h + 2, 0xFFFFF4D0);
        context.getMatrices().pop();
    }

    private static float smooth(float t) {
        return t * t * (3 - 2 * t);
    }

    /** O livro 3D: fechado mostra a capa; abrindo, gira e se desdobra. */
    private void renderModel(DrawContext context, float t) {
        float unit = MathHelper.lerp(t, closedUnit, 12 * scale); // pixels por unidade do modelo
        MatrixStack matrices = context.getMatrices();
        matrices.push();
        matrices.translate(MathHelper.lerp(t, closedX, centerX), MathHelper.lerp(t, closedY, centerY), 40);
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
        matrices.translate(centerX, centerY - 48 * scale, 100); // z acima do modelo, abaixo das dicas
        matrices.scale(scale, scale, 1);

        List<Entry> list = shown();
        int pages = Math.max(1, (list.size() + PER_PAGE - 1) / PER_PAGE);
        page = Math.min(page, pages - 1);
        boolean still = flip == 0;
        int under = flip > 0 ? flipFrom : page; // a página esquerda que fica por baixo da folha

        matrices.push();
        matrices.translate(-72, 0, 0);
        paper(context, 0, 0, 0, 72, 96, 0);
        grid(context, font, list, under, still ? ux + 72 : -1, uy);
        matrices.pop();
        paper(context, 0, 0, 0, 72, 96, 0);
        detail(context, font, still ? ux : -1, uy);
        context.fill(-1, 0, 1, 96, 0x40503010); // vinco
        paper(context, 63, 80, 0, 6, 13, -3);   // fita

        if (!still) { // a folha passa de um lado ao outro, achatando-se no meio
            float e = smooth(flipTime);
            double angle = Math.PI * (flip > 0 ? e : 1 - e);
            float width = (float) Math.abs(Math.cos(angle));
            float lift = (float) Math.sin(angle);
            boolean right = Math.cos(angle) >= 0;
            matrices.push();
            matrices.translate(right ? 0 : -72 * width, -2 * lift, 180);
            matrices.scale(width, 1 + 0.04f * lift, 1);
            paper(context, 0, 0, 0, 72, 96, 0);
            if (right) detail(context, font, -1, uy);
            else grid(context, font, list, flip > 0 ? page : flipFrom, -1, uy);
            matrices.translate(0, 0, 170);
            context.fill(0, 0, 72, 96, (int) (70 * lift) << 24 | 0x402A10);
            context.fill(right ? 70 : 0, 0, right ? 72 : 2, 96, 0x60402A10); // borda da folha
            matrices.pop();
        }
        matrices.pop();
    }

    /** Página esquerda (0..72 × 0..96): a grade de receitas. */
    private void grid(DrawContext context, TextRenderer font, List<Entry> list, int index, double ux, double uy) {
        int pages = Math.max(1, (list.size() + PER_PAGE - 1) / PER_PAGE);
        index = MathHelper.clamp(index, 0, pages - 1);
        for (int i = 0; i < PER_PAGE && index * PER_PAGE + i < list.size(); i++) {
            Entry entry = list.get(index * PER_PAGE + i);
            int x = 7 + i % 3 * 18, y = 5 + i / 3 * 18;
            boolean hover = ux >= x - 0.5 && ux < x + 17.5 && uy >= y - 0.5 && uy < y + 17.5;
            if (entry == picked) context.fill(x - 1, y - 1, x + 18, y + 18, WELL_PICKED);
            context.fill(x, y, x + 17, y + 17, plan(entry).ready() ? WELL_READY : WELL);
            if (hover) context.fill(x, y, x + 17, y + 17, 0x50FFFFFF);
            context.drawItem(entry.output(), x, hover ? y - 1 : y);
            if (hover) tooltip = entry.output();
        }
        boolean foot = ux >= 0 && ux < 72 && uy >= 76;
        if (index > 0) context.drawText(font, "<", 7, 82, foot && ux < 36 ? 0xFFC8641E : INK, false);
        if (index < pages - 1) context.drawText(font, ">", 60, 82, foot && ux >= 36 ? 0xFFC8641E : INK, false);
        String number = (index + 1) + "/" + pages;
        context.drawText(font, number, 36 - font.getWidth(number) / 2, 82, INK, false);
    }

    /** Página direita (0..72 × 0..96): a receita escolhida e os botões. */
    private void detail(DrawContext context, TextRenderer font, double ux, double uy) {
        if (picked != null) renderPicked(context, font, ux, uy);
        boolean overFilter = ux >= 4 && ux < 16 && uy >= 79 && uy < 93;
        context.fill(4, 80, 15, 92, onlyReady ? WELL_PICKED : overFilter ? 0x405A3C18 : WELL);
        context.drawText(font, "✔", 6, 82, onlyReady ? 0xFFFFFFFF : INK, false);
        if (overFilter) tooltipText = Text.translatable("handsonvinery.book.only_ready");
    }

    private void renderPicked(DrawContext context, TextRenderer font, double ux, double uy) {
        Plan plan = plan(picked);
        int slide = Math.round((1 - smooth(shownPick)) * 4);
        context.drawItem(picked.output(), 28, 5 + slide);
        if (ux >= 28 && ux < 44 && uy >= 5 && uy < 21) tooltip = picked.output();

        List<OrderedText> lines = font.wrapLines(picked.output().getName(), 64);
        int y = 24 + slide;
        for (int i = 0; i < Math.min(2, lines.size()); i++, y += 9) {
            context.drawText(font, lines.get(i), 36 - font.getWidth(lines.get(i)) / 2, y, INK, false);
        }
        context.fill(10, 44, 62, 45, 0x405A3C18);

        for (int n = 0; n < picked.needs().size() && n < 8; n++) {
            Need need = picked.needs().get(n);
            int x = 3 + n % 4 * 17, top = 48 + n / 4 * 16 + slide;
            ItemStack stack = icon(need);
            context.fill(x, top, x + 16, top + 16, plan.have()[n] ? WELL_READY : 0x40A03020);
            context.drawItem(stack, x, top);
            if (need.juice() != null) {
                int step = Math.max(1, PlatformHelper.getMaxFluidIncrease());
                context.getMatrices().push();
                context.getMatrices().translate(0, 0, 160);
                context.drawText(font, "" + (need.amount() + step - 1) / step, x + 11, top + 9, 0xFFFFFFFF, true);
                context.getMatrices().pop();
            }
            if (ux >= x && ux < x + 16 && uy >= top && uy < top + 16) tooltip = stack;
        }

        boolean done = placed && System.nanoTime() - placedAt < 900_000_000L;
        boolean ready = plan.ready();
        boolean hover = ready && ux >= 18 && ux < 68 && uy >= 76;
        context.fill(18, 80, 68, 92, done || ready ? hover ? 0xFF85A847 : 0xFF6E8B3A : WELL);
        Text button = done ? Text.literal("✔")
                : Text.translatable(ready ? "handsonvinery.book.place" : "handsonvinery.book.missing");
        context.drawText(font, button, 43 - font.getWidth(button) / 2, 82, done || ready ? 0xFFFFFFFF : INK, false);
    }
}
