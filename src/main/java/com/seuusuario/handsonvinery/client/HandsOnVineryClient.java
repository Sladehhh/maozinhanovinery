package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.Sprite;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ItemStackParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.recipe.Ingredient;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;
import net.satisfy.vinery.core.recipe.FermentationBarrelRecipe;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStream;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class HandsOnVineryClient implements ClientModInitializer {
    private static final Identifier LIQUID = new Identifier("handsonvinery", "textures/misc/liquid.png");
    private static final Identifier STICK = new Identifier("handsonvinery", "textures/misc/stick.png");
    private static final Identifier WHITE = new Identifier("handsonvinery", "textures/misc/white.png");
    private static final int FULL_BRIGHT = 0xF000F0;
    /** Total fixo de pedacinhos, seja qual for a quantidade de ingredientes (economiza FPS). */
    private static final int CRUMBS = 12;
    private static final Map<Item, Sprite> CHUNK_SPRITES = new HashMap<>();
    /** Silhueta 16×16 de cada ícone, para desenhar o contorno de destaque. */
    private static final Map<Item, boolean[]> MASKS = new HashMap<>();
    /** Garrafas vazias afundando na bebida. */
    private static final List<Flying> SINKING = new ArrayList<>();
    private static final long FLY_NANOS = 450_000_000L;
    // despejo de garrafa: chegar, inclinar, escorrer, voltar e sair (tempos do Hands-On Delight)
    private static final double ARRIVE = 0.3, TIP = 0.2, FLOW = 0.55, BACK = 0.2, AWAY = 0.3;
    private static final double POUR_TIME = ARRIVE + TIP + FLOW + BACK + AWAY;

    static final Map<BlockPos, HandsOnVineryPackets.BarrelSnapshot> BARRELS = new HashMap<>();
    static final Map<BlockPos, HandsOnVineryPackets.PressSnapshot> PRESSES = new HashMap<>();
    private static final Map<BlockPos, Float> ANGLES = new HashMap<>();
    private static final Map<BlockPos, Long> LAST_TURN = new HashMap<>();
    private static final Map<BlockPos, Long> RECEIVED = new HashMap<>();
    private static final Map<BlockPos, OpenStation> OPEN = new HashMap<>();
    /** Radianos já mexidos em cada barril: quanto os ingredientes se desfizeram. */
    private static final Map<BlockPos, Float> STIRRED = new HashMap<>();
    /** Lado de onde cada prensa foi aberta, para as garrafas não mudarem de lugar. */
    private static final Map<BlockPos, Direction> PRESS_VIEW = new HashMap<>();
    private static final List<Flying> FLYING = new ArrayList<>();
    private static final List<Pour> POURS = new ArrayList<>();
    private static float stirSound;
    private static float boilSound;
    private static World lastWorld;
    private static ClientPlayerEntity heldPlayer;
    private static boolean hadNoGravity;
    private static int ticks;

    /** Item saindo da estação. */
    private record Flying(BlockPos pos, ItemStack stack, Vec3d from, long start) {}

    /** Garrafa sendo despejada. */
    private static final class Pour {
        final BlockPos pos;
        final ItemStack stack;
        final String drink;
        final long start;
        boolean sounded;

        Pour(BlockPos pos, ItemStack stack, String drink, long start) {
            this.pos = pos;
            this.stack = stack;
            this.drink = drink;
            this.start = start;
        }

        double age(long now) {
            return (now - start) / 1.0e9;
        }
    }

    /** Algo clicável dentro da estação. */
    record Target(int slot, Vec3d at, ItemPhysics.Body body) {}

    static void turn(BlockPos pos, float radians) {
        ANGLES.merge(pos, radians, Float::sum);
        LAST_TURN.put(pos, System.nanoTime());
    }

    static boolean turning(BlockPos pos) {
        return System.nanoTime() - LAST_TURN.getOrDefault(pos, 0L) < 200_000_000L;
    }

    @Override
    public void onInitializeClient() {
        HandsOnVineryMod.clientOpener = HandsOnVineryClient::open;
        ClientSettings.load();
        HandsOnVineryMod.clientEnabled = ClientSettings::enabled;
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientSettings.send());
        ClientPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.SYNC_BARREL, (client, handler, buf, sender) -> {
            var snapshot = HandsOnVineryPackets.BarrelSnapshot.read(buf);
            client.execute(() -> {
                checkWorld(client.world);
                BARRELS.put(snapshot.pos(), snapshot);
                RECEIVED.put(snapshot.pos(), System.nanoTime());
            });
        });
        ClientPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.SYNC_PRESS, (client, handler, buf, sender) -> {
            var snapshot = HandsOnVineryPackets.PressSnapshot.read(buf);
            client.execute(() -> {
                checkWorld(client.world);
                PRESSES.put(snapshot.pos(), snapshot);
                RECEIVED.put(snapshot.pos(), System.nanoTime());
            });
        });
        ClientPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.FLY, (client, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            buf.readBoolean(); // barril ou prensa: a estação aberta já informa
            int zone = buf.readVarInt();
            ItemStack stack = buf.readItemStack();
            client.execute(() -> {
                checkWorld(client.world);
                thrown(pos, zone, stack);
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            clear();
            StationCameraManager.reset();
        }));
        ClientTickEvents.END_CLIENT_TICK.register(HandsOnVineryClient::tickStations);
        ClientTickEvents.END_CLIENT_TICK.register(HandsOnVineryClient::particles);
        WorldRenderEvents.AFTER_ENTITIES.register(HandsOnVineryClient::render);
    }

    private static void clear() {
        BARRELS.clear();
        PRESSES.clear();
        ANGLES.clear();
        LAST_TURN.clear();
        RECEIVED.clear();
        FLYING.clear();
        POURS.clear();
        STIRRED.clear();
        PRESS_VIEW.clear();
        CHUNK_SPRITES.clear();
        MASKS.clear();
        SINKING.clear();
        OPEN.clear();
        heldPlayer = null;
    }

    private static void checkWorld(World world) {
        if (world != lastWorld) {
            clear();
            StationCameraManager.reset();
            lastWorld = world;
        }
    }

    private static void open(BlockPos pos) {
        MinecraftClient client = MinecraftClient.getInstance();
        checkWorld(client.world);
        BlockState state = client.world.getBlockState(pos);
        boolean barrel = VineryBarrelAdapter.isBarrel(state);
        if (!barrel && !ApplePressAdapter.isPress(state)) return;
        Direction facing = state.get(barrel ? HorizontalFacingBlock.FACING : ApplePressBlock.FACING);
        // a câmera fica do lado em que o jogador está
        Vec3d toPlayer = client.player.getPos().subtract(pos.toCenterPos());
        boolean front = toPlayer.x * facing.getOffsetX() + toPlayer.z * facing.getOffsetZ() >= 0;
        Direction view = front ? facing : facing.getOpposite();

        OpenStation old = OPEN.remove(pos);
        if (old != null) old.restore(client.world);
        OpenStation station = new OpenStation(client.world, pos, barrel, facing, view);
        OPEN.put(station.pos, station);
        if (!barrel) PRESS_VIEW.put(station.pos, view);
        station.sound(client, true);
        client.player.swingHand(Hand.MAIN_HAND);

        StationFocus camera = barrel ? new BarrelCameraController(pos, view, 1) : new PressCameraController(pos, view, 1);
        findGhosts(client.world, station, camera.cameraPos());
        station.sideTaken = barrel
                && !client.world.getBlockState(pos.offset(view.getOpposite().rotateYClockwise())).isAir();
        StationCameraManager.open(camera);
        client.setScreen(barrel ? new BarrelInteractionScreen(station) : new PressInteractionScreen(station));
    }

    /**
     * Somem os blocos de cima, o bloco em que a câmera fica e o que estiver no caminho da visão
     * acima da estação. Os vizinhos na mesma altura continuam.
     */
    private static void findGhosts(World world, OpenStation station, Vec3d camera) {
        BlockPos pos = station.pos;
        int above = station.barrel ? 1 : 2;
        for (int up = above; up < above + 3; up++) consider(world, station, pos.up(up));

        // a câmera e uma pequena folga em volta dela, para nenhuma face passar rente à lente
        for (double x = -0.6; x <= 0.6; x += 0.6) {
            for (double y = -0.6; y <= 0.6; y += 0.6) {
                for (double z = -0.6; z <= 0.6; z += 0.6) {
                    consider(world, station, BlockPos.ofFloored(camera.x + x, camera.y + y, camera.z + z));
                }
            }
        }

        // linhas de visão da câmera até vários pontos da estação
        double[] heights = station.barrel ? new double[]{0.3, 0.9} : new double[]{0.3, 1.0, 1.8};
        for (double u : new double[]{0.05, 0.5, 0.95}) {
            for (double w : new double[]{-0.4, 0.0, 0.52}) {
                for (double y : heights) {
                    Vec3d from = StationGeometry.local(pos, station.view, u, y, w);
                    Vec3d path = camera.subtract(from);
                    int steps = (int) (path.length() / 0.12) + 2;
                    for (int i = 0; i <= steps; i++) {
                        Vec3d at = from.add(path.multiply((double) i / steps));
                        BlockPos found = BlockPos.ofFloored(at.x, at.y, at.z);
                        if (found.getY() > pos.getY()) consider(world, station, found);
                    }
                }
            }
        }
    }

    private static void consider(World world, OpenStation station, BlockPos at) {
        if (station.isOwn(at) || station.ghosts.containsKey(at) || station.ghosts.size() >= 128) return;
        BlockState state = world.getBlockState(at);
        if (state.isAir() || !state.getFluidState().isEmpty()) return;
        station.addGhost(world, at);
    }

    /** O jogador está apoiado em algum bloco que foi escondido? */
    private static boolean standingOnHidden(ClientPlayerEntity player) {
        Box feet = player.getBoundingBox().offset(0, -0.1, 0);
        for (OpenStation station : OPEN.values()) {
            if (feet.intersects(new Box(station.pos))) return true;
            if (!station.barrel && feet.intersects(new Box(station.pos.up()))) return true;
            for (BlockPos at : station.ghosts.keySet()) {
                if (feet.intersects(new Box(at))) return true;
            }
        }
        return false;
    }

    /** Sem gravidade enquanto o bloco sob os pés está escondido, para não cair dentro dele. */
    private static void holdPlayer(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null) return;
        boolean need = standingOnHidden(player);
        if (need && heldPlayer != player) {
            heldPlayer = player;
            hadNoGravity = player.hasNoGravity();
            player.setNoGravity(true);
        } else if (!need && heldPlayer == player) {
            player.setNoGravity(hadNoGravity);
            heldPlayer = null;
        }
        if (need) {
            Vec3d velocity = player.getVelocity();
            player.setVelocity(velocity.x, 0, velocity.z);
        }
    }

    /**
     * Quem não é desenhado enquanto a estação está aberta: o próprio jogador (há mods que desenham
     * o corpo dele) e tudo o que estiver em cima dela ou na frente da câmera.
     */
    public static boolean hidesEntity(Entity entity) {
        if (!StationCameraManager.isActive() || OPEN.isEmpty()) return false;
        if (entity == MinecraftClient.getInstance().player) return true;
        Box box = entity.getBoundingBox().expand(0.15);
        for (OpenStation station : OPEN.values()) {
            BlockPos pos = station.pos;
            if (box.intersects(new Box(pos).expand(0.2, 0, 0.2).stretch(0, 3.5, 0))) return true;
            Vec3d camera = (station.barrel ? new BarrelCameraController(pos, station.view, 1)
                    : new PressCameraController(pos, station.view, 1)).cameraPos();
            for (double u : new double[]{0.0, 0.5, 1.0}) {
                if (box.raycast(StationGeometry.local(pos, station.view, u, 0.8, 0), camera).isPresent()) return true;
            }
        }
        return false;
    }

    /** Mudanças de bloco só aqui, fora do desenho do mundo. */
    private static void tickStations(MinecraftClient client) {
        if (client.world == null || client.world != lastWorld) return;
        holdPlayer(client);
        for (Iterator<OpenStation> it = OPEN.values().iterator(); it.hasNext(); ) {
            OpenStation station = it.next();
            if (!station.valid(client.world) || !station.update(client.world)) {
                station.restore(client.world);
                it.remove();
            }
        }
    }

    /** O servidor sincroniza a cada segundo; silêncio longo = o bloco não existe mais. */
    static boolean stale(OpenStation station) {
        long last = Math.max(RECEIVED.getOrDefault(station.pos, 0L), station.opened);
        return System.nanoTime() - last > 4_000_000_000L;
    }

    static void closeStation(OpenStation station) {
        station.close(MinecraftClient.getInstance());
    }

    /** Itens sincronizados da estação (índice = slot), ou null. */
    static List<ItemStack> items(OpenStation station) {
        if (station.barrel) {
            var snapshot = BARRELS.get(station.pos);
            return snapshot == null ? null : snapshot.items();
        }
        var snapshot = PRESSES.get(station.pos);
        return snapshot == null ? null : snapshot.items();
    }

    private static float fill(BlockPos pos) {
        var snapshot = BARRELS.get(pos);
        if (snapshot == null || snapshot.state().maxFluid() <= 0) return 0;
        return Math.min(1f, (float) snapshot.state().fluid() / snapshot.state().maxFluid());
    }

    /** Há garrafas dissolvidas nos espaços de ingrediente? */
    private static boolean hasDissolved(List<ItemStack> items) {
        for (int slot = 1; slot <= 3; slot++) {
            if (VineryBarrelAdapter.isBottle(items.get(slot))) return true;
        }
        return false;
    }

    /** Altura da superfície que o barril deve ter, ou -1 se está seco. Fundo em 3 px, cheio em 12 px. */
    private static double targetLevel(BlockPos pos) {
        var snapshot = BARRELS.get(pos);
        if (snapshot == null) return -1;
        if (fill(pos) > 0) return (3 + 9 * Math.max(0.2, fill(pos))) / 16.0;
        if (!snapshot.items().get(5).isEmpty()) return 8 / 16.0; // vinho pronto
        boolean water = hasDissolved(snapshot.items()) || POURS.stream().anyMatch(p -> p.pos.equals(pos));
        return water ? 7 / 16.0 : -1;
    }

    private static List<FermentationBarrelRecipe> recipes;
    private static Object recipeSource;

    /** A receita que o barril está fazendo: mesmo suco e todos os ingredientes presentes. */
    private static FermentationBarrelRecipe recipeFor(List<ItemStack> items, String juice) {
        var manager = MinecraftClient.getInstance().world.getRecipeManager();
        // lista guardada para não percorrer todas as receitas a cada quadro
        if (manager != recipeSource || recipes == null || recipes.isEmpty()) {
            recipeSource = manager;
            recipes = new ArrayList<>();
            for (var recipe : manager.values()) {
                if (recipe instanceof FermentationBarrelRecipe barrel) recipes.add(barrel);
            }
        }
        FermentationBarrelRecipe best = null;
        int bestSize = -1;
        for (FermentationBarrelRecipe recipe : recipes) {
            if (!recipe.getJuiceType().equals(juice)) continue;
            boolean[] used = new boolean[4];
            boolean matches = true;
            int size = 0;
            for (Ingredient ingredient : recipe.getIngredients()) {
                if (ingredient.isEmpty()) continue;
                size++;
                boolean found = false;
                for (int slot = 1; slot <= 3 && !found; slot++) {
                    if (!used[slot] && ingredient.test(items.get(slot))) found = used[slot] = true;
                }
                matches &= found;
            }
            if (matches && size > bestSize) {
                best = recipe;
                bestSize = size;
            }
        }
        return best;
    }

    private static String drinkColorKey(BlockPos pos) {
        var snapshot = BARRELS.get(pos);
        if (snapshot == null) return "water";
        var state = snapshot.state();
        ItemStack done = snapshot.items().get(5);
        if (fill(pos) > 0) { // o suco vai ganhando a cor do vinho conforme fermenta (mexer acelera)
            FermentationBarrelRecipe recipe = state.time() > 0 ? recipeFor(snapshot.items(), state.juice()) : null;
            if (recipe == null) return state.juice();
            String wine = DrinkColors.key(MinecraftClient.getInstance(),
                    recipe.getOutput(MinecraftClient.getInstance().world.getRegistryManager()));
            return DrinkColors.blend(state.juice(), wine, progress(pos, state.time(), state.maxTime()));
        }
        // o suco acabou e o vinho está pronto: o barril mostra a cor dele
        if (!done.isEmpty()) return DrinkColors.key(MinecraftClient.getInstance(), done);
        // barril sem suco: a cor das garrafas que se dissolveram
        List<String> keys = new ArrayList<>();
        for (int slot = 1; slot <= 3; slot++) {
            ItemStack stack = snapshot.items().get(slot);
            if (VineryBarrelAdapter.isBottle(stack)) keys.add(DrinkColors.key(MinecraftClient.getInstance(), stack));
        }
        if (keys.isEmpty()) {
            for (Pour pour : POURS) {
                if (pour.pos.equals(pos)) keys.add(pour.drink);
            }
        }
        return keys.isEmpty() ? "water" : DrinkColors.mix(keys);
    }

    private static ItemPhysics.Body body(OpenStation station, int slot, ItemStack stack) {
        ItemPhysics.Body body = new ItemPhysics.Body(slot, stack.copyWithCount(1));
        if (!station.barrel) {
            body.upright = true;
            body.half = 0.13;
            body.radius = 0.075;
        }
        return body;
    }

    /** O servidor avisou que um item foi colocado. */
    private static void thrown(BlockPos pos, int slot, ItemStack stack) {
        OpenStation station = OPEN.get(pos);
        if (station == null) return;
        if (station.barrel && slot <= 3 && VineryBarrelAdapter.isBottle(stack)) {
            String drink = DrinkColors.key(MinecraftClient.getInstance(), stack); // cor pelo nome da garrafa
            long now = System.nanoTime();
            POURS.removeIf(p -> p.pos.equals(station.pos) && p.age(now) < ARRIVE);
            POURS.add(new Pour(station.pos, stack, drink, now));
            return;
        }
        if (!station.barrel) sound(MinecraftClient.getInstance(), station.pos, "plop", 0.4f, 0.8f);
        if (station.barrel && slot >= 4) { // a garrafa vazia também some dentro da bebida
            SINKING.add(new Flying(station.pos, stack,
                    StationGeometry.local(station.pos, station.view, 0.45, 0, 0.05), System.nanoTime()));
            return;
        }
        // pilha já no limite visível: joga de novo um dos pedaços
        List<ItemPhysics.Body> same = station.physics.bodies.stream()
                .filter(b -> b.slot == slot && !b.crumb).toList();
        if (same.size() >= pieces(station)) {
            station.physics.bodies.remove(same.get(0));
            station.physics.drop(same.get(0));
        }
    }

    /** Quantos itens inteiros aparecem por espaço: não depende de quantos foram colocados. */
    private static int pieces(OpenStation station) {
        return station.barrel ? 1 : 3;
    }

    /** Faz os pedaços soltos acompanharem o inventário e avança a física. */
    private static void simulate(MinecraftClient client, OpenStation station) {
        ItemPhysics physics = station.physics;
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - station.lastPhysics) / 1.0e9);
        station.lastPhysics = now;

        if (station.barrel) {
            moveStick(station, seconds, now);
            // o nível sobe aos poucos, e só depois que a garrafa começa a escorrer
            boolean waiting = POURS.stream().anyMatch(p -> p.pos.equals(station.pos) && p.age(now) < ARRIVE + TIP);
            double target = targetLevel(station.pos);
            if (target < 0) {
                station.level = -1;
            } else if (station.level < 0) {
                station.level = station.filled && waiting ? 3 / 16.0 : target;
            } else if (!waiting) {
                station.level += (target - station.level) * Math.min(1, seconds * 1.6);
            }
            station.flow += physics.swirl * seconds;
            physics.liquid = station.level;
            // seco: os ingredientes descansam sobre a grade, perto da borda
            physics.floor = station.level < 0 ? 13 / 16.0 : 3 / 16.0;
            physics.stick = station.lift() > 0.6f;
            physics.stickX = station.stickX;
            physics.stickZ = station.stickZ;
            physics.stickVX = station.stickVX;
            physics.stickVZ = station.stickVZ;
        }

        List<ItemStack> items = items(station);
        if (items != null) {
            int first = station.barrel ? 1 : 0;
            int last = station.barrel ? 3 : 0;
            for (int slot = first; slot <= last; slot++) {
                ItemStack stack = items.get(slot);
                boolean loose = !stack.isEmpty() && !(station.barrel && VineryBarrelAdapter.isBottle(stack));
                int wanted = loose ? pieces(station) : 0;
                int found = 0;
                for (Iterator<ItemPhysics.Body> it = physics.bodies.iterator(); it.hasNext(); ) {
                    ItemPhysics.Body b = it.next();
                    if (b.slot != slot || b.crumb) continue;
                    if (loose && ItemStack.canCombine((ItemStack) b.item, stack) && found < wanted) {
                        found++;
                    } else { // retirado ou consumido
                        FLYING.add(new Flying(station.pos, (ItemStack) b.item, world(station, b), now));
                        it.remove();
                        sound(client, station.pos, "scoop", 0.5f, 1.0f);
                    }
                }
                for (int late = 0; found < wanted; found++, late++) {
                    if (station.filled) physics.drop(body(station, slot, stack)).delay = late * 0.16;
                    else physics.rest(body(station, slot, stack));
                }
            }
            station.filled = true;
            if (station.barrel) crumble(station);
        }
        physics.update(seconds);

        if (!physics.splashes.isEmpty()) {
            double[] first = physics.splashes.get(0);
            splash(client, station, first[0], first[1], first[2]);
            sound(client, station.pos, "plop", 0.5f, 0.9f + client.world.random.nextFloat() * 0.2f);
            physics.splashes.clear();
        }
    }

    /** O graveto segue o mouse como uma mola sem balanço; a correnteza nasce do movimento dele. */
    private static void moveStick(OpenStation station, double seconds, long now) {
        for (double left = seconds; left > 1.0e-6; left -= 1.0 / 120) {
            double step = Math.min(left, 1.0 / 120);
            station.stickVX += ((station.targetX - station.stickX) * 110 - station.stickVX * 21) * step;
            station.stickVZ += ((station.targetZ - station.stickZ) * 110 - station.stickVZ * 21) * step;
            station.stickX += station.stickVX * step;
            station.stickZ += station.stickVZ * step;
        }
        double speed = Math.hypot(station.stickVX, station.stickVZ);
        ItemPhysics physics = station.physics;
        if (speed > 0.08) {
            LAST_TURN.put(station.pos, now);
            double x = station.stickX, z = station.stickZ;
            double spin = (z * station.stickVX - x * station.stickVZ) / Math.max(x * x + z * z, 0.02);
            physics.swirl += (Math.max(-7, Math.min(7, spin)) - physics.swirl) * Math.min(1, seconds * 5);
            STIRRED.merge(station.pos, (float) (speed * seconds * 6), Float::sum);
            station.travel += speed * seconds;
        } else { // a correnteza perde metade da força a cada 0,9 s e sobra uma deriva lenta
            physics.swirl = 0.12 + (physics.swirl - 0.12) * Math.pow(0.5, seconds / 0.9);
        }
        // avisa o servidor a cada trecho mexido com o graveto na mão
        if (station.grabbed && station.travel >= 0.3 && now - station.lastStir >= 100_000_000L) {
            station.lastStir = now;
            station.travel = 0;
            var buf = PacketByteBufs.create();
            buf.writeBlockPos(station.pos);
            ClientPlayNetworking.send(HandsOnVineryPackets.STIR, buf);
        }
    }

    /** Leva o graveto na direção do ponto do mundo apontado, sem atravessar as paredes. */
    static void aimStick(OpenStation station, Vec3d point, double offsetX, double offsetZ) {
        double[] local = stickLocal(station, point);
        station.targetX = MathHelper.clamp(local[0] + offsetX, -0.28, 0.28);
        station.targetZ = MathHelper.clamp(local[1] + offsetZ, -0.34, 0.34);
    }

    /** Ponto do mundo em coordenadas do graveto: x à direita da câmera, z para ela. */
    static double[] stickLocal(OpenStation station, Vec3d point) {
        Vec3d center = StationGeometry.local(station.pos, station.view, 0.5, 0, 0);
        Vec3d right = StationGeometry.local(station.pos, station.view, 1.5, 0, 0).subtract(center);
        Vec3d front = StationGeometry.local(station.pos, station.view, 0.5, 0, 1).subtract(center);
        Vec3d d = point.subtract(center);
        return new double[]{d.x * right.x + d.z * right.z, d.x * front.x + d.z * front.z};
    }

    /** Altura em que o mouse move o graveto: a superfície, ou a grade quando seco. */
    static double stickPlane(OpenStation station) {
        return station.pos.getY() + (station.level > 0 ? station.level : 0.82);
    }

    /**
     * Inclinação em graus {em Z, em X}: para fora do centro, com a ponta de cima atrasada no movimento.
     * É limitada para a haste passar por dentro da borda (y = 1) sem atravessar a parede.
     */
    private static double[] stickTilt(OpenStation station) {
        double z = -station.stickX / 0.3 * 16 + MathHelper.clamp(station.stickVX * 10, -10.0, 10.0);
        double x = station.stickZ / 0.36 * 16 - MathHelper.clamp(station.stickVZ * 10, -10.0, 10.0);
        // altura da ponta de baixo até pouco acima da borda
        double height = 1.02 - stickBottom(station);
        // paredes internas a 0,375 e 0,4375 do centro, menos meia haste e o contorno
        double limitX = 0.285, limitZ = 0.347;
        double outX = MathHelper.clamp(-Math.tan(Math.toRadians(z)),
                Math.min(0, -(limitX + station.stickX) / height), Math.max(0, (limitX - station.stickX) / height));
        z = -Math.toDegrees(Math.atan(outX));
        double cos = Math.cos(Math.toRadians(z));
        double outZ = MathHelper.clamp(Math.tan(Math.toRadians(x)) / cos,
                Math.min(0, -(limitZ + station.stickZ) / height), Math.max(0, (limitZ - station.stickZ) / height));
        x = Math.toDegrees(Math.atan(outZ * cos));
        return new double[]{z, x};
    }

    /** Quanto mais se mexe, mais pedacinhos os ingredientes soltam. */
    private static void crumble(OpenStation station) {
        ItemPhysics physics = station.physics;
        List<ItemPhysics.Body> whole = physics.bodies.stream().filter(b -> !b.crumb && b.delay <= 0).toList();
        physics.bodies.removeIf(c -> c.crumb && physics.bodies.stream()
                .noneMatch(b -> !b.crumb && ((ItemStack) b.item).getItem() == ((ItemStack) c.item).getItem()));
        if (physics.bodies.stream().noneMatch(b -> !b.crumb)) {
            STIRRED.remove(station.pos);
            return;
        }
        int wanted = Math.min(CRUMBS, (int) (STIRRED.getOrDefault(station.pos, 0f) / 1.5f));
        int found = (int) physics.bodies.stream().filter(b -> b.crumb).count();
        for (; found < wanted && !whole.isEmpty(); found++) {
            physics.crumble(whole.get(found % whole.size()));
        }
    }

    /** Gotinhas onde algo caiu na bebida. */
    private static void splash(MinecraftClient client, OpenStation station, double x, double y, double z) {
        Vec3d at = StationGeometry.local(station.pos, station.view, 0.5 + x, y + 0.03, z);
        for (int i = 0; i < 2; i++) {
            client.world.addParticle(ParticleTypes.SPLASH, at.x + (client.world.random.nextDouble() - 0.5) * 0.12,
                    at.y, at.z + (client.world.random.nextDouble() - 0.5) * 0.12, 0, 0, 0);
        }
    }

    /** Sons do Hands-On Delight, tocados só para quem está usando a estação. */
    private static void sound(MinecraftClient client, BlockPos pos, String name, float volume, float pitch) {
        client.world.playSound(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                SoundEvent.of(new Identifier("handsonvinery", name)), SoundCategory.BLOCKS, volume, pitch, false);
    }

    private static Vec3d world(OpenStation station, ItemPhysics.Body b) {
        return StationGeometry.local(station.pos, station.view, 0.5 + b.x, b.y, b.z);
    }

    /** Posição dos slots que não ficam soltos: garrafas e resultado. */
    private static Vec3d fixedSpot(OpenStation station, int slot) {
        BlockPos pos = station.pos;
        Direction view = station.view;
        if (!station.barrel) return pressBottle(pos, view, slot);
        double y = station.level > 0 ? station.level + 0.08 : 0.94;
        return StationGeometry.local(pos, view, slot == 4 ? 0.23 : 0.77, y, -0.3);
    }

    /** Garrafas em pé embaixo da bandeja da prensa. */
    private static Vec3d pressBottle(BlockPos pos, Direction view, int slot) {
        return StationGeometry.local(pos, view, slot == 2 ? 0.3 : 0.7, 0.16, 0.36);
    }

    private static int[] fixedSlots(OpenStation station) {
        // no barril as garrafas ficam dissolvidas na bebida
        return station.barrel ? new int[0] : new int[]{2, 3};
    }

    static List<Target> targets(OpenStation station) {
        List<Target> targets = new ArrayList<>();
        List<ItemStack> items = items(station);
        if (items == null) return targets;
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.delay <= 0 && !b.crumb) targets.add(new Target(b.slot, world(station, b), b));
        }
        // o mosto aparece como polpa no fundo do cesto
        if (!station.barrel && !items.get(1).isEmpty()) {
            targets.add(new Target(1, StationGeometry.local(station.pos, station.view, 0.5, 0.66, -0.12), null));
        }
        // a torneira serve o vinho pronto, quando se olha o barril de frente
        if (station.barrel && station.view == station.facing.getOpposite() && !items.get(5).isEmpty()) {
            targets.add(new Target(5, StationGeometry.local(station.pos, station.view, 0.69, 0.56, 0.52), null));
        }
        for (int slot : fixedSlots(station)) {
            if (!items.get(slot).isEmpty()) targets.add(new Target(slot, fixedSpot(station, slot), null));
        }
        return targets;
    }

    private static boolean near(Vec3d camera, BlockPos pos) {
        return camera.squaredDistanceTo(pos.toCenterPos()) < 256;
    }

    /** Progresso de 0 a 1, estimado entre uma sincronização e outra. */
    private static float progress(BlockPos pos, int value, int max) {
        if (value <= 0 || max <= 0) return 0;
        long extra = Math.min(20, (System.nanoTime() - RECEIVED.getOrDefault(pos, 0L)) / 50_000_000L);
        return Math.min(1f, (float) (value + extra) / max);
    }

    private static void particles(MinecraftClient client) {
        World world = client.world;
        if (world == null || client.player == null || client.isPaused() || ++ticks % 3 != 0) return;
        Vec3d eye = client.player.getEyePos();

        if (ClientSettings.enabled()) readyParticles(client, world, eye);
        stirSound = Math.max(0, stirSound - 0.15f);
        boilSound = Math.max(0, boilSound - 0.15f);
        for (var snapshot : BARRELS.values()) {
            BlockPos pos = snapshot.pos();
            OpenStation station = OPEN.get(pos);
            if (station == null || station.level < 0) continue;
            if (turning(pos)) {
                if (stirSound <= 0) {
                    sound(client, pos, "stir", 0.7f, 0.95f + world.random.nextFloat() * 0.1f);
                    stirSound = 0.6f;
                }
            }
            if (snapshot.state().time() > 0) { // fermentando: bolhas e borbulhar
                double x = (world.random.nextDouble() - 0.5) * 0.6;
                double z = (world.random.nextDouble() - 0.5) * 0.7;
                Vec3d at = StationGeometry.local(pos, station.view, 0.5 + x, station.level + 0.02, z);
                world.addParticle(ParticleTypes.BUBBLE_POP, at.x, at.y, at.z, 0, 0.01, 0);
                if (boilSound <= 0) {
                    sound(client, pos, "blub", 0.32f, 0.9f + world.random.nextFloat() * 0.3f);
                    boilSound = 1.7f;
                }
            }
        }

        for (var snapshot : PRESSES.values()) {
            BlockPos pos = snapshot.pos();
            if (!OPEN.containsKey(pos) || !near(eye, pos)) continue;
            Direction facing = OPEN.get(pos).view;
            var s = snapshot.state();
            double u = 0.4 + world.random.nextDouble() * 0.2;
            if (s.progress1() > 0) {
                Vec3d at = StationGeometry.local(pos, facing, u, 0.62, 0.32);
                world.addParticle(new DustParticleEffect(new Vector3f(0.85f, 0.45f, 0.08f), 0.7f), at.x, at.y, at.z, 0, -0.1, 0);
                ItemStack fruit = snapshot.items().get(0);
                if (turning(pos) && !fruit.isEmpty()) {
                    world.addParticle(new ItemStackParticleEffect(ParticleTypes.ITEM, fruit), at.x, at.y + 0.15, at.z,
                            (world.random.nextDouble() - 0.5) * 0.1, 0.08, (world.random.nextDouble() - 0.5) * 0.1);
                }
            }
            if (s.progress2() > 0) {
                Vec3d at = StationGeometry.local(pos, facing, u, 0.52, 0.34);
                world.addParticle(ParticleTypes.FALLING_HONEY, at.x, at.y, at.z, 0, 0, 0);
            }
        }
    }

    /** Partículas de poção, na cor da bebida, quando a fermentação passa de 75% (barril aberto ou fechado). */
    private static void readyParticles(MinecraftClient client, World world, Vec3d eye) {
        for (var snapshot : BARRELS.values()) {
            BlockPos pos = snapshot.pos();
            var state = snapshot.state();
            if (state.maxTime() <= 0 || state.time() <= 0 || !near(eye, pos)) continue;
            float ready = (float) state.time() / state.maxTime();
            if (ready < 0.75f) continue;
            OpenStation open = OPEN.get(pos);
            if (open == null && !VineryBarrelAdapter.isBarrel(world.getBlockState(pos))) continue;
            // esta rotina roda a cada 3 ticks: a chance cresce conforme fica pronto
            if (world.random.nextFloat() > 0.35f + 0.65f * (ready - 0.75f) * 4) continue;
            double y = pos.getY() + (open != null && open.level > 0 ? open.level + 0.05 : 1.05);
            float[] c = color(drinkColorKey(pos));
            world.addParticle(ParticleTypes.ENTITY_EFFECT,
                    pos.getX() + 0.5 + (world.random.nextDouble() - 0.5) * 0.6, y,
                    pos.getZ() + 0.5 + (world.random.nextDouble() - 0.5) * 0.6,
                    Math.min(1, c[0] * 1.4), Math.min(1, c[1] * 1.4 + 0.1), Math.min(1, c[2] * 1.4 + 0.1));
        }
    }

    private static void render(WorldRenderContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (context.consumers() == null || context.world() == null) return;
        checkWorld(context.world());
        World world = context.world();
        MatrixStack matrices = context.matrixStack();
        VertexConsumerProvider consumers = context.consumers();
        Vec3d camera = context.camera().getPos();
        matrices.push();
        matrices.translate(-camera.x, -camera.y, -camera.z);

        for (OpenStation station : OPEN.values()) {
            BlockPos pos = station.pos;
            simulate(client, station);
            glow(station);
            if (station.barrel) {
                renderBarrel(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.up()));
            } else {
                renderPress(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.offset(station.view)));
            }
        }

        if (ClientSettings.enabled()) renderClosedPresses(client, world, matrices, consumers, camera);
        renderFlying(client, world, matrices, consumers);
        renderPours(client, world, matrices, consumers);
        renderSinking(client, world, matrices, consumers);
        matrices.pop();
    }

    /** As garrafas continuam embaixo da prensa depois que a tela é fechada. */
    private static void renderClosedPresses(MinecraftClient client, World world, MatrixStack matrices,
                                            VertexConsumerProvider consumers, Vec3d camera) {
        for (var snapshot : PRESSES.values()) {
            BlockPos pos = snapshot.pos();
            if (OPEN.containsKey(pos) || !near(camera, pos)) continue;
            BlockState state = world.getBlockState(pos);
            if (!ApplePressAdapter.isPress(state)) continue;
            Direction view = PRESS_VIEW.getOrDefault(pos, state.get(ApplePressBlock.FACING));
            int light = WorldRenderer.getLightmapCoordinates(world, pos.offset(view));
            for (int slot = 2; slot <= 3; slot++) {
                item(client, matrices, consumers, snapshot.items().get(slot), pressBottle(pos, view, slot),
                        -view.asRotation(), 0, 0.3f, 0.3f, light);
            }
        }
    }

    /** Barril sem a tampa, com o líquido, os ingredientes e o graveto lá dentro. */
    private static void renderBarrel(MinecraftClient client, OpenStation station, MatrixStack matrices,
                                     VertexConsumerProvider consumers, int light) {
        BlockPos pos = station.pos;
        model(client, station, matrices, consumers, StationModels.BARREL, light);
        if (!station.sideTaken || station.lift() < 0.5f) renderLid(client, station, matrices, consumers, light);

        var snapshot = BARRELS.get(pos);
        if (snapshot == null) return;
        double level = station.level;
        float yaw = -station.view.asRotation();

        if (level > 0) {
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + level, pos.getZ() + 0.5);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
            surface(matrices, consumers, station, drinkColorKey(pos), light);
            matrices.pop();
        } else {
            model(client, station, matrices, consumers, StationModels.BARREL_RACK, light);
        }

        int crumbs = 0;
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.crumb) crumbs++;
        }
        float size = 0.28f * (1 - 0.3f * Math.min(1f, (float) crumbs / CRUMBS));
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.crumb || b.delay > 0) continue;
            float hover = (float) b.hover;
            float shown = size * (1 + 0.14f * hover);
            Vec3d at = world(station, b).add(0, 0.07 * hover, 0);
            item(client, matrices, consumers, (ItemStack) b.item, at,
                    yaw + (float) Math.toDegrees(b.yaw), (float) Math.toDegrees(b.tilt), shown, shown, light);
            if (hover > 0.3f) {
                outline(client, matrices, consumers, (ItemStack) b.item, at,
                        yaw + (float) Math.toDegrees(b.yaw), (float) Math.toDegrees(b.tilt), shown, shown);
            }
        }
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (!b.crumb) continue;
            chunk(client, matrices, consumers, (ItemStack) b.item, world(station, b).add(0, 0.004, 0),
                    (float) Math.toDegrees(b.yaw), 0.065f, 0.028f, b.seed, light);
        }

        // graveto do Delight: haste em pé, com a ponta na bebida, inclinada para fora
        if (station.lift() > 0.99f) {
            float glow = station.stickGlow;
            double bottom = stickBottom(station) + 0.06 * glow;
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + bottom, pos.getZ() + 0.5);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
            double[] tilt = stickTilt(station);
            matrices.translate(station.stickX, 0, station.stickZ);
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) tilt[0]));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees((float) tilt[1]));
            stick(matrices, consumers, light);
            if (glow > 0.3f) stickOutline(matrices, consumers);
            matrices.pop();
        }
    }

    private static double stickBottom(OpenStation station) {
        return station.level > 0 ? Math.max(0.2, station.level - 0.14) : 0.81;
    }

    /** O cursor está sobre o graveto? Testa alguns pontos ao longo da haste. */
    static boolean stickHit(OpenStation station, double x, double y) {
        if (!station.barrel || station.lift() < 0.99f) return false;
        double[] tilt = stickTilt(station);
        double tz = Math.toRadians(tilt[0]), tx = Math.toRadians(tilt[1]);
        for (double t = 0.2; t <= 0.76; t += 0.11) {
            Vec3d at = StationGeometry.local(station.pos, station.view,
                    0.5 + station.stickX - Math.cos(tx) * Math.sin(tz) * t,
                    stickBottom(station) + Math.cos(tx) * Math.cos(tz) * t,
                    station.stickZ + Math.sin(tx) * t);
            if (StationCameraManager.raycast(x, y, new Box(at, at).expand(0.07)).isPresent()) return true;
        }
        return false;
    }

    /** Aproxima o brilho de cada coisa do valor desejado, para subir e descer suave. */
    private static void glow(OpenStation station) {
        long now = System.nanoTime();
        float step = Math.min(1f, (now - station.lastGlow) / 1.0e9f * 12);
        station.lastGlow = now;
        for (ItemPhysics.Body b : station.physics.bodies) {
            b.hover += ((b == station.hoverBody ? 1 : 0) - b.hover) * step;
        }
        for (int slot = 0; slot < station.slotGlow.length; slot++) {
            station.slotGlow[slot] += ((slot == station.hoverSlot ? 1 : 0) - station.slotGlow[slot]) * step;
        }
        station.stickGlow += ((station.hoverStick ? 1 : 0) - station.stickGlow) * step;
    }

    /** Contorno claro (e uma borda escura por fora) em volta do ícone do item. */
    private static void outline(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                ItemStack stack, Vec3d at, float yawDegrees, float tiltDegrees,
                                float width, float height) {
        if (stack.isEmpty()) return;
        boolean[] mask = MASKS.computeIfAbsent(stack.getItem(), item -> mask(client, stack));
        matrices.push();
        matrices.translate(at.x, at.y, at.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yawDegrees));
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(tiltDegrees));
        matrices.scale(width, height, width);
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(WHITE));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        float pixel = 1f / 16;
        for (int column = -2; column < 18; column++) {
            for (int row = -2; row < 18; row++) {
                if (opaque(mask, column, row)) continue;
                boolean inner = near(mask, column, row, 1);
                if (!inner && !near(mask, column, row, 2)) continue;
                float shade = inner ? 1f : 0.12f, alpha = inner ? 1f : 0.85f;
                // o modo FIXED vira o ícone 180°: a coluna 0 da textura fica em +x
                float x1 = 0.5f - column * pixel, x0 = x1 - pixel;
                float y1 = 0.5f - row * pixel, y0 = y1 - pixel;
                vertex(buffer, m, n, x0, y1, 0, 0, 0, shade, shade, shade, alpha, FULL_BRIGHT);
                vertex(buffer, m, n, x0, y0, 0, 0, 1, shade, shade, shade, alpha, FULL_BRIGHT);
                vertex(buffer, m, n, x1, y0, 0, 1, 1, shade, shade, shade, alpha, FULL_BRIGHT);
                vertex(buffer, m, n, x1, y1, 0, 1, 0, shade, shade, shade, alpha, FULL_BRIGHT);
            }
        }
        matrices.pop();
    }

    private static boolean opaque(boolean[] mask, int column, int row) {
        return column >= 0 && column < 16 && row >= 0 && row < 16 && mask[row * 16 + column];
    }

    private static boolean near(boolean[] mask, int column, int row, int distance) {
        for (int dx = -distance; dx <= distance; dx++) {
            for (int dy = -distance; dy <= distance; dy++) {
                if (opaque(mask, column + dx, row + dy)) return true;
            }
        }
        return false;
    }

    /** Lê o PNG do ícone para saber quais pixels são visíveis. */
    private static boolean[] mask(MinecraftClient client, ItemStack stack) {
        boolean[] mask = new boolean[256];
        Identifier sprite = client.getItemRenderer().getModel(stack, client.world, null, 0)
                .getParticleSprite().getContents().getId();
        var resource = client.getResourceManager()
                .getResource(new Identifier(sprite.getNamespace(), "textures/" + sprite.getPath() + ".png"));
        if (resource.isEmpty()) return mask;
        try (InputStream stream = resource.get().getInputStream(); NativeImage image = NativeImage.read(stream)) {
            int size = image.getWidth(); // texturas animadas: vale o primeiro quadro
            for (int row = 0; row < 16; row++) {
                for (int column = 0; column < 16; column++) {
                    mask[row * 16 + column] = (image.getColor(column * size / 16, row * size / 16) >>> 24) > 20;
                }
            }
        } catch (IOException e) {
            System.err.println("[handsonvinery] Sem contorno para " + sprite + ": " + e.getMessage());
        }
        return mask;
    }

    /** Contorno do graveto: uma casca um pouco maior, só com as faces de trás. */
    private static void stickOutline(MatrixStack matrices, VertexConsumerProvider consumers) {
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(WHITE));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        float g = 0.014f;
        float x0 = -1f / 16 - g, x1 = 1f / 16 + g, y0 = -g, y1 = 12f / 16 + g;
        float[][][] faces = { // 4 cantos e, por último, a normal
                {{x0, y1, x1}, {x0, y0, x1}, {x1, y0, x1}, {x1, y1, x1}, {0, 0, 1}},
                {{x1, y1, x0}, {x1, y0, x0}, {x0, y0, x0}, {x0, y1, x0}, {0, 0, -1}},
                {{x1, y1, x1}, {x1, y0, x1}, {x1, y0, x0}, {x1, y1, x0}, {1, 0, 0}},
                {{x0, y1, x0}, {x0, y0, x0}, {x0, y0, x1}, {x0, y1, x1}, {-1, 0, 0}},
                {{x0, y1, x0}, {x0, y1, x1}, {x1, y1, x1}, {x1, y1, x0}, {0, 1, 0}},
                {{x0, y0, x1}, {x0, y0, x0}, {x1, y0, x0}, {x1, y0, x1}, {0, -1, 0}},
        };
        for (float[][] face : faces) {
            // centro e normal no espaço da câmera: só desenha o que está virado para longe
            Vector3f center = new Vector3f(
                    (face[0][0] + face[2][0]) / 2, (face[0][1] + face[2][1]) / 2, (face[0][2] + face[2][2]) / 2);
            m.transformPosition(center);
            Vector3f normal = n.transform(new Vector3f(face[4][0], face[4][1], face[4][2]));
            if (normal.dot(center) <= 0) continue;
            for (int i = 0; i < 4; i++) {
                vertex(buffer, m, n, face[i][0], face[i][1], face[i][2], 0, 0, 1, 1, 1, 1, FULL_BRIGHT);
            }
        }
    }

    /** Haste de 2 × 12 × 2 px, com a textura da concha da panela do Farmer's Delight. */
    private static void stick(MatrixStack matrices, VertexConsumerProvider consumers, int light) {
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityCutoutNoCull(STICK));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        float h = 1f / 16, top = 12f / 16;
        float v0 = 2f / 16, v1 = 14f / 16, u = 2f / 16;
        face(buffer, m, n, -h, 0, h, h, 0, h, top, u, v0, 0, v1, 0.8f, light);
        face(buffer, m, n, h, 0, -h, -h, 0, -h, top, u, v0, 0, v1, 0.8f, light);
        face(buffer, m, n, h, 0, h, h, 0, -h, top, 0, v0, u, v1, 0.65f, light);
        face(buffer, m, n, -h, 0, -h, -h, 0, h, top, 0, v0, u, v1, 0.65f, light);
        vertex(buffer, m, n, -h, top, -h, 0, 0, 1, 1, 1, 1, light);
        vertex(buffer, m, n, -h, top, h, 0, u, 1, 1, 1, 1, light);
        vertex(buffer, m, n, h, top, h, u, u, 1, 1, 1, 1, light);
        vertex(buffer, m, n, h, top, -h, u, 0, 1, 1, 1, 1, light);
    }

    /** Face vertical de (x0, z0) a (x1, z1), de y até a altura dada. */
    private static void face(VertexConsumer buffer, Matrix4f m, Matrix3f n, float x0, float y, float z0,
                             float x1, float y1, float z1, float height, float u0, float v0, float u1, float v1,
                             float shade, int light) {
        vertex(buffer, m, n, x0, y + height, z0, u0, v0, shade, shade, shade, 1, light);
        vertex(buffer, m, n, x0, y, z0, u0, v1, shade, shade, shade, 1, light);
        vertex(buffer, m, n, x1, y1, z1, u1, v1, shade, shade, shade, 1, light);
        vertex(buffer, m, n, x1, y1 + height, z1, u1, v0, shade, shade, shade, 1, light);
    }

    /** Pedaço sólido de um item: um bloquinho com um recorte da textura dele. */
    private static void chunk(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                              ItemStack stack, Vec3d at, float yawDegrees, float width, float height, int seed,
                              int light) {
        Sprite sprite = CHUNK_SPRITES.computeIfAbsent(stack.getItem(),
                item -> client.getItemRenderer().getModel(stack, client.world, null, 0).getParticleSprite());
        int px = 4 + seed % 6, py = 5 + (seed / 7) % 6; // miolo do ícone, que costuma ser opaco
        float u0 = MathHelper.lerp(px / 16f, sprite.getMinU(), sprite.getMaxU());
        float u1 = MathHelper.lerp((px + 2) / 16f, sprite.getMinU(), sprite.getMaxU());
        float v0 = MathHelper.lerp(py / 16f, sprite.getMinV(), sprite.getMaxV());
        float v1 = MathHelper.lerp((py + 2) / 16f, sprite.getMinV(), sprite.getMaxV());
        float h = width / 2;

        matrices.push();
        matrices.translate(at.x, at.y, at.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yawDegrees));
        VertexConsumer buffer = consumers.getBuffer(
                RenderLayer.getEntityCutoutNoCull(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        vertex(buffer, m, n, -h, height, -h, u0, v0, 1, 1, 1, 1, light);
        vertex(buffer, m, n, -h, height, h, u0, v1, 1, 1, 1, 1, light);
        vertex(buffer, m, n, h, height, h, u1, v1, 1, 1, 1, 1, light);
        vertex(buffer, m, n, h, height, -h, u1, v0, 1, 1, 1, 1, light);
        face(buffer, m, n, -h, 0, h, h, 0, h, height, u0, v0, u1, v1, 0.8f, light);
        face(buffer, m, n, h, 0, -h, -h, 0, -h, height, u0, v0, u1, v1, 0.8f, light);
        face(buffer, m, n, h, 0, h, h, 0, -h, height, u0, v0, u1, v1, 0.6f, light);
        face(buffer, m, n, -h, 0, -h, -h, 0, h, height, u0, v0, u1, v1, 0.6f, light);
        matrices.pop();
    }

    /** Polpa no fundo do cesto: montinhos first..first+count-1 de uma grade fixa de 12. */
    private static void pulp(MinecraftClient client, OpenStation station, MatrixStack matrices,
                             VertexConsumerProvider consumers, ItemStack stack, int first, int count,
                             float flatten, int light) {
        if (stack.isEmpty()) return;
        for (int i = first; i < first + count && i < 12; i++) {
            int cell = (i * 5) % 12; // ordem espalhada
            int hash = (cell * 7919 + 131) & 0xFFFF;
            double x = (cell % 4 - 1.5) * 0.11 + (hash % 5 - 2) * 0.006;
            double z = (cell / 4 - 1) * 0.14 + (hash / 5 % 5 - 2) * 0.006;
            float height = (0.04f + (hash % 7) * 0.01f) * flatten;
            Vec3d at = StationGeometry.local(station.pos, station.view, 0.5 + x, 10.0 / 16, z);
            chunk(client, matrices, consumers, stack, at, hash % 4 * 90 + hash % 13, 0.12f, height, hash, light);
        }
    }

    private static double smooth(double t) {
        t = MathHelper.clamp(t, 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }

    /** A tampa sai e fica encostada no lado direito (mesma curva do barril do Hands-On Delight). */
    private static void renderLid(MinecraftClient client, OpenStation station, MatrixStack matrices,
                                  VertexConsumerProvider consumers, int light) {
        double t = station.lift();
        double k = smooth(t), j = 1 - k;
        // Bézier: (0,0) -> (0,3) -> (8.5,3.5) -> (9.75,-9.75), em pixels
        double right = (3 * j * k * k * 8.5 + k * k * k * 9.75) / 16;
        double up = (3 * j * j * k * 3 + 3 * j * k * k * 3.5 - k * k * k * 9.75) / 16;
        float turn = (float) (68 * smooth((t - 0.15) / 0.7));
        BlockPos pos = station.pos;
        float yaw = -station.view.asRotation();
        double cx = pos.getX() + 0.5, cy = pos.getY() + 15.5 / 16, cz = pos.getZ() + 0.5;

        matrices.push();
        matrices.translate(cx, cy, cz);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
        matrices.translate(right, up, 0);
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(-turn));
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-yaw));
        matrices.translate(-cx, -cy, -cz);
        model(client, station, matrices, consumers, StationModels.BARREL_LID, light);
        matrices.pop();
    }

    /** Garrafa vazia que cai na bebida, afunda e desaparece. */
    private static void renderSinking(MinecraftClient client, World world, MatrixStack matrices,
                                      VertexConsumerProvider consumers) {
        long now = System.nanoTime();
        SINKING.removeIf(f -> now - f.start() >= 1_400_000_000L);
        for (Flying f : SINKING) {
            OpenStation station = OPEN.get(f.pos());
            if (station == null) continue;
            double t = (now - f.start()) / 1.0e9;
            double surface = station.level > 0 ? station.level : 0.82;
            double fall = Math.min(1, t / 0.45), melt = MathHelper.clamp((t - 0.45) / 0.95, 0.0, 1.0);
            double y = 1.5 + (surface - 1.5) * fall * fall - 0.18 * melt;
            Vec3d at = new Vec3d(f.from().x, f.pos().getY() + y, f.from().z);
            float size = 0.3f * (float) (1 - melt);
            item(client, matrices, consumers, f.stack(), at, -station.view.asRotation(), (float) (100 * melt),
                    size, size, WorldRenderer.getLightmapCoordinates(world, f.pos().up()));
        }
    }

    /** A garrafa chega, inclina sobre a boca do barril, escorre para dentro e vai embora. */
    private static void renderPours(MinecraftClient client, World world, MatrixStack matrices,
                                    VertexConsumerProvider consumers) {
        long now = System.nanoTime();
        POURS.removeIf(p -> p.age(now) >= POUR_TIME);
        for (Pour pour : POURS) {
            OpenStation station = OPEN.get(pour.pos);
            if (station == null) continue;
            double t = pour.age(now);
            float yaw = -station.view.asRotation();
            Vec3d above = StationGeometry.local(station.pos, station.view, 0.66, 1.36, 0);
            Vec3d outside = StationGeometry.local(station.pos, station.view, 1.15, 1.2, 0.5);
            double arrived = t < ARRIVE ? smooth(t / ARRIVE) : 1 - smooth((t - ARRIVE - TIP - FLOW - BACK) / AWAY);
            Vec3d at = outside.lerp(above, arrived).add(0, Math.sin(Math.PI * arrived) * 0.12, 0);
            double tip = t < ARRIVE + TIP + FLOW ? smooth((t - ARRIVE) / TIP)
                    : 1 - smooth((t - ARRIVE - TIP - FLOW) / BACK);
            int light = WorldRenderer.getLightmapCoordinates(world, station.pos.up());

            matrices.push();
            matrices.translate(at.x, at.y, at.z);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) (115 * tip)));
            matrices.scale(0.36f, 0.36f, 0.36f);
            client.getItemRenderer().renderItem(pour.stack, ModelTransformationMode.FIXED, light,
                    OverlayTexture.DEFAULT_UV, matrices, consumers, client.world, 0);
            matrices.pop();

            if (t < ARRIVE + TIP || t >= ARRIVE + TIP + FLOW || station.level < 0) continue;
            Vec3d lip = StationGeometry.local(station.pos, station.view, 0.53, 1.30, 0);
            double bottom = station.pos.getY() + station.level;
            matrices.push();
            matrices.translate(lip.x, bottom, lip.z);
            for (int side = 0; side < 2; side++) { // dois planos cruzados formam o filete
                matrices.push();
                matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw + side * 90));
                stream(matrices, consumers, 0.022f, (float) (lip.y - bottom), pour.drink, light);
                matrices.pop();
            }
            matrices.pop();
            if (!pour.sounded) {
                pour.sounded = true;
                sound(client, station.pos, "pour", 0.8f, 1.0f);
            }
            if (client.world.random.nextInt(6) == 0) splash(client, station, 0.03, station.level, 0);
        }
    }

    private static void stream(MatrixStack matrices, VertexConsumerProvider consumers, float half, float height,
                               String drink, int light) {
        float[] c = color(drink);
        float v = (System.nanoTime() / 30_000_000L % 16) / 512f;
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(LIQUID));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        vertex(buffer, m, n, -half, height, 0, 0, v, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, -half, 0, 0, 0, v + 1f / 32, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, half, 0, 0, 0.1f, v + 1f / 32, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, half, height, 0, 0.1f, v, c[0], c[1], c[2], 1, light);
    }

    /** Prensa com o cesto de ripas; a tampa e o parafuso originais descem sobre a fruta. */
    private static void renderPress(MinecraftClient client, OpenStation station, MatrixStack matrices,
                                    VertexConsumerProvider consumers, int light) {
        BlockPos pos = station.pos;
        model(client, station, matrices, consumers, StationModels.PRESS_LOWER, light);
        model(client, station, matrices, consumers, StationModels.PRESS_FRAME, light);

        var snapshot = PRESSES.get(pos);
        float mashing = 0;
        float pressing = 0;
        boolean loaded = false;
        if (snapshot != null) {
            var s = snapshot.state();
            mashing = progress(pos, s.progress1(), s.max1());
            pressing = progress(pos, s.progress2(), s.max2());
            loaded = !snapshot.items().get(0).isEmpty() || !snapshot.items().get(1).isEmpty();
        }
        boolean turning = turning(pos);
        station.movePlate(loaded && (mashing > 0 || pressing > 0 || turning));

        float lift = station.lift();
        float away = lift * (1 - station.plate);
        float pulse = turning ? (float) Math.abs(Math.sin(System.nanoTime() / 9.0e7)) : 0;
        float pressY = 15f - 2.2f * Math.max(mashing, pressing) - 0.4f * pulse;
        float plateY = 16f + (pressY - 16f) * station.plate * lift; // em pixels do modelo

        if (away < 0.999f) {
            float up = Math.min(1f, away * 2) * 3f;
            float back = Math.max(0f, (away - 0.4f) / 0.6f) * 0.75f;
            matrices.push();
            matrices.translate(-station.view.getOffsetX() * back, (plateY + up) / 16f,
                    -station.view.getOffsetZ() * back);
            model(client, station, matrices, consumers, StationModels.PRESS_PLATE, light);
            matrices.pop();
        }

        // parafuso: vai da tampa (ou da trave, se ela saiu) até o manípulo
        float base = away > 0.05f ? 24f : plateY + 3f;
        matrices.push();
        matrices.translate(0, base / 16f, 0);
        matrices.translate(0, pos.getY(), 0);
        matrices.scale(1f, (29f - base) / 16f, 1f);
        matrices.translate(0, -pos.getY(), 0);
        model(client, station, matrices, consumers, StationModels.PRESS_ROD, light);
        matrices.pop();

        // manípulo gira com o mouse
        matrices.push();
        matrices.translate(pos.getX() + 0.5, 29f / 16f, pos.getZ() + 0.5);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotation(ANGLES.getOrDefault(pos, 0f)));
        matrices.translate(-(pos.getX() + 0.5), 0, -(pos.getZ() + 0.5));
        model(client, station, matrices, consumers, StationModels.PRESS_KNOB, light);
        matrices.pop();

        // a tampa só atrapalha os itens quando está sobre o cesto
        station.physics.ceiling = away < 0.05f && station.plate > 0.9f ? plateY / 16f : 10;

        if (snapshot == null) return;
        float yaw = -station.view.asRotation();
        float squash = Math.max(mashing, pressing) * 0.6f + 0.12f * pulse;

        ItemStack fruit = snapshot.items().get(0);
        ItemStack mash = snapshot.items().get(1);
        // os itens inteiros vão encolhendo enquanto a polpa toma o lugar deles
        float whole = 1 - 0.75f * mashing;
        if (mashing < 0.9f) {
            for (ItemPhysics.Body b : station.physics.bodies) {
                if (b.delay > 0 || b.slot != 0) continue;
                float flatten = (float) Math.min(b.squash, 1 - squash);
                float height = 0.3f * flatten * whole;
                float hover = (float) b.hover;
                Vec3d at = world(station, b).add(0, height / 2 - b.half * b.squash + 0.07 * hover, 0);
                float width = 0.3f * whole * (1 + (1 - flatten) * 0.4f) * (1 + 0.14f * hover);
                item(client, matrices, consumers, (ItemStack) b.item, at, yaw, (float) Math.toDegrees(b.tilt),
                        width, height, light);
                if (hover > 0.3f) {
                    outline(client, matrices, consumers, (ItemStack) b.item, at, yaw,
                            (float) Math.toDegrees(b.tilt), width, height);
                }
            }
        }
        int room = mash.isEmpty() ? 12 : 6; // divide os 12 montinhos entre fruta e mosto
        pulp(client, station, matrices, consumers, fruit, 12 - room, Math.round(room * mashing),
                1 - 0.3f * pulse, light);
        // o mosto (maçã amassada, mel...) já é polpa, e afunda enquanto é espremido
        pulp(client, station, matrices, consumers, mash, 0, mash.isEmpty() || fruit.isEmpty() ? 12 : 6,
                1 - 0.5f * pressing - 0.2f * pulse, light);

        if (mashing > 0 || pressing > 0) { // suco juntando no fundo do cesto
            ItemStack source = pressing > 0 ? snapshot.items().get(1) : fruit;
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + (10.0 + 0.6 * Math.max(mashing, pressing)) / 16.0,
                    pos.getZ() + 0.5);
            liquid(matrices, consumers, 0, 4f / 16f, 4f / 16f, Registries.ITEM.getId(source.getItem()).getPath(), light);
            matrices.pop();
        }

        for (int slot : fixedSlots(station)) { // garrafa e resultado, embaixo da bandeja
            float hover = station.slotGlow[slot];
            float shown = 0.3f * (1 + 0.14f * hover);
            Vec3d at = fixedSpot(station, slot).add(0, 0.05 * hover, 0);
            ItemStack bottle = snapshot.items().get(slot);
            item(client, matrices, consumers, bottle, at, yaw, 0, shown, shown, light);
            if (hover > 0.3f) outline(client, matrices, consumers, bottle, at, yaw, 0, shown, shown);
        }
    }

    private static void item(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                             ItemStack stack, Vec3d at, float yawDegrees, float tiltDegrees,
                             float width, float height, int light) {
        if (stack.isEmpty()) return;
        matrices.push();
        matrices.translate(at.x, at.y, at.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yawDegrees));
        matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(tiltDegrees));
        matrices.scale(width, height, width);
        client.getItemRenderer().renderItem(stack, ModelTransformationMode.FIXED, light, OverlayTexture.DEFAULT_UV,
                matrices, consumers, client.world, 0);
        matrices.pop();
    }

    private static void renderFlying(MinecraftClient client, World world, MatrixStack matrices,
                                     VertexConsumerProvider consumers) {
        long now = System.nanoTime();
        FLYING.removeIf(f -> now - f.start() >= FLY_NANOS);
        for (Flying f : FLYING) {
            OpenStation station = OPEN.get(f.pos());
            if (station == null) continue;
            Vec3d to = f.from().add(station.view.getOffsetX() * 0.7, 0.6, station.view.getOffsetZ() * 0.7);
            double t = (double) (now - f.start()) / FLY_NANOS;
            Vec3d at = f.from().lerp(to, t).add(0, Math.sin(Math.PI * t) * 0.3, 0);
            item(client, matrices, consumers, f.stack(), at, -station.view.asRotation(), 0, 0.26f, 0.26f,
                    WorldRenderer.getLightmapCoordinates(world, f.pos().up()));
        }
    }

    /** Desenha um dos modelos de StationModels na posição e direção do bloco. */
    private static void model(MinecraftClient client, OpenStation station, MatrixStack matrices,
                              VertexConsumerProvider consumers, float[][] quads, int light) {
        BlockPos pos = station.pos;
        var atlas = client.getSpriteAtlas(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE);
        Sprite[] sprites = new Sprite[StationModels.TEXTURES.length];
        for (int i = 0; i < sprites.length; i++) {
            sprites[i] = atlas.apply(new Identifier("vinery", StationModels.TEXTURES[i]));
        }

        matrices.push();
        matrices.translate(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(station.modelAngle()));
        matrices.translate(-0.5, 0, -0.5);
        VertexConsumer buffer = consumers.getBuffer(
                RenderLayer.getEntityCutoutNoCull(SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        for (float[] quad : quads) {
            Sprite sprite = sprites[(int) quad[0]];
            float shade = quad[2] * switch ((int) quad[1]) { // mesmo sombreamento dos blocos do jogo
                case 0 -> 1f;
                case 1 -> 0.5f;
                case 2 -> station.sideways() ? 0.6f : 0.8f;
                default -> station.sideways() ? 0.8f : 0.6f;
            };
            for (int i = 0; i < 4; i++) {
                int o = 3 + i * 5;
                float u = MathHelper.lerp(quad[o + 3] / 16f, sprite.getMinU(), sprite.getMaxU());
                float v = MathHelper.lerp(quad[o + 4] / 16f, sprite.getMinV(), sprite.getMaxV());
                vertex(buffer, m, n, quad[o], quad[o + 1], quad[o + 2], u, v, shade, shade, shade, 1, light);
            }
        }
        matrices.pop();
    }

    /**
     * Superfície do barril: um quadrado por pixel, com a cor calculada num desenho que gira junto
     * com o graveto (mais torcido quanto mais rápido se mexe), espuma ao redor dele e brilhos.
     */
    private static void surface(MatrixStack matrices, VertexConsumerProvider consumers, OpenStation station,
                                String juice, int light) {
        float[] c = color(juice);
        double flow = station.flow;
        double swirl = station.physics.swirl;
        double now = System.nanoTime() / 1.0e9;
        boolean stirring = turning(station.pos);
        double stickX = station.physics.stickX, stickZ = station.physics.stickZ;
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(WHITE));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        float pixel = 1f / 16;

        for (int i = 0; i < 12; i++) {
            for (int j = 0; j < 14; j++) {
                float x0 = -0.375f + i * pixel, z0 = -0.4375f + j * pixel;
                double x = x0 + pixel / 2, z = z0 + pixel / 2;
                double r = Math.sqrt(x * x + z * z);
                double phi = Math.atan2(-z, x) - flow + swirl * (r - 0.25) * 0.9;
                double u = r * Math.cos(phi), v = r * Math.sin(phi);
                double wave = Math.sin(u * 19 + Math.sin(v * 13)) + Math.sin(v * 23 - u * 7)
                        + 0.9 * Math.sin(2 * phi + r * 24) + 0.25 * Math.sin(now * 1.7 + i * 5 + j * 3);
                float level = wave < -1 ? 0.74f : wave < 0 ? 0.87f : wave < 1.1 ? 1f : 1.2f;
                if (i == 0 || j == 0 || i == 11 || j == 13) level *= 0.8f; // sombra das paredes
                if (stirring && Math.hypot(x - stickX, z - stickZ) < 0.095) level *= 1.3f; // espuma

                // brilho: alguns pixels acendem de vez em quando
                int hash = (i * 73856093) ^ (j * 19349663);
                double phase = (now * 0.9 + (hash & 1023) / 1023.0 * 5) % 5;
                float glint = (hash >>> 10) % 4 == 0 && phase < 0.5
                        ? (float) Math.sin(Math.PI * phase / 0.5) : 0;

                float cr = Math.min(1, c[0] * level), cg = Math.min(1, c[1] * level), cb = Math.min(1, c[2] * level);
                cr += (1 - cr) * glint * 0.75f;
                cg += (1 - cg) * glint * 0.75f;
                cb += (1 - cb) * glint * 0.75f;
                int l = glint > 0.3f ? FULL_BRIGHT : light;
                vertex(buffer, m, n, x0, 0, z0, 0, 0, cr, cg, cb, 0.97f, l);
                vertex(buffer, m, n, x0, 0, z0 + pixel, 0, 1, cr, cg, cb, 0.97f, l);
                vertex(buffer, m, n, x0 + pixel, 0, z0 + pixel, 1, 1, cr, cg, cb, 0.97f, l);
                vertex(buffer, m, n, x0 + pixel, 0, z0, 1, 0, cr, cg, cb, 0.97f, l);
            }
        }

        // cintilações em cruz, que boiam com a correnteza
        for (int k = 0; k < 5; k++) {
            double twinkle = (now * 0.7 + k * 0.63) % 1.6;
            if (twinkle > 0.7) continue;
            float s = (float) Math.sin(Math.PI * twinkle / 0.7) * 0.04f;
            double a = flow + k * 1.9, radius = 0.1 + (k % 3) * 0.09;
            float x = (float) (Math.cos(a) * radius), z = (float) (-Math.sin(a) * radius);
            sparkle(buffer, m, n, x, z, s, s * 0.22f);
            sparkle(buffer, m, n, x, z, s * 0.22f, s);
        }
    }

    private static void sparkle(VertexConsumer buffer, Matrix4f m, Matrix3f n, float x, float z,
                                float hx, float hz) {
        float y = 0.006f;
        vertex(buffer, m, n, x - hx, y, z - hz, 0, 0, 1, 1, 1, 0.9f, FULL_BRIGHT);
        vertex(buffer, m, n, x - hx, y, z + hz, 0, 1, 1, 1, 1, 0.9f, FULL_BRIGHT);
        vertex(buffer, m, n, x + hx, y, z + hz, 1, 1, 1, 1, 1, 0.9f, FULL_BRIGHT);
        vertex(buffer, m, n, x + hx, y, z - hz, 1, 0, 1, 1, 1, 0.9f, FULL_BRIGHT);
    }

    private static float[] color(String drink) {
        return DrinkColors.of(drink);
    }

    /** Superfície em mosaico, um pixel da textura por pixel do bloco (textura de 32 quadros). */
    private static void liquid(MatrixStack matrices, VertexConsumerProvider consumers, float y, float hx, float hz,
                               String juice, int light) {
        float[] c = color(juice);
        int frame = (int) (System.nanoTime() / 140_000_000L % 32);
        float u0 = 0.5f - hx, u1 = 0.5f + hx;
        float v0 = (frame + 0.5f - hz) / 32f, v1 = (frame + 0.5f + hz) / 32f;
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(LIQUID));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        vertex(buffer, m, n, -hx, y, -hz, u0, v0, c[0], c[1], c[2], 0.97f, light);
        vertex(buffer, m, n, -hx, y, hz, u0, v1, c[0], c[1], c[2], 0.97f, light);
        vertex(buffer, m, n, hx, y, hz, u1, v1, c[0], c[1], c[2], 0.97f, light);
        vertex(buffer, m, n, hx, y, -hz, u1, v0, c[0], c[1], c[2], 0.97f, light);
    }

    private static void vertex(VertexConsumer buffer, Matrix4f m, Matrix3f n, float x, float y, float z,
                               float u, float v, float r, float g, float b, float a, int light) {
        buffer.vertex(m, x, y, z).color(r, g, b, a).texture(u, v).overlay(OverlayTexture.DEFAULT_UV)
                .light(light).normal(n, 0, 1, 0).next();
    }
}
