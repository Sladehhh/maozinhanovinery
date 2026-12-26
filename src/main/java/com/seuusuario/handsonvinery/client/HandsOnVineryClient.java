package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.texture.Sprite;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ItemStackParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;
import net.satisfy.vinery.core.util.JuiceUtil;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class HandsOnVineryClient implements ClientModInitializer {
    private static final Identifier LIQUID = new Identifier("minecraft", "textures/block/water_still.png");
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
    private static final List<Flying> FLYING = new ArrayList<>();
    private static final List<Pour> POURS = new ArrayList<>();
    private static final List<Ripple> RIPPLES = new ArrayList<>();
    private static float stirSound;
    private static float boilSound;
    private static World lastWorld;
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

    /** Ondinha na superfície, em coordenadas da estação. */
    private record Ripple(BlockPos pos, double x, double z, long start) {}

    /** Algo clicável dentro da estação. */
    record Target(int slot, Vec3d at) {}

    static void turn(BlockPos pos, float radians) {
        ANGLES.merge(pos, radians, Float::sum);
        LAST_TURN.put(pos, System.nanoTime());
    }

    private static boolean turning(BlockPos pos) {
        return System.nanoTime() - LAST_TURN.getOrDefault(pos, 0L) < 200_000_000L;
    }

    @Override
    public void onInitializeClient() {
        HandsOnVineryMod.clientOpener = HandsOnVineryClient::open;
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
        RIPPLES.clear();
        OPEN.clear();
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
        if (barrel && !client.world.getBlockState(pos.up()).isAir()) {
            client.player.sendMessage(Text.translatable("handsonvinery.blocked"), true);
            return;
        }
        Direction facing = state.get(barrel ? HorizontalFacingBlock.FACING : ApplePressBlock.FACING);
        // a câmera fica do lado em que o jogador está
        Vec3d toPlayer = client.player.getPos().subtract(pos.toCenterPos());
        boolean front = toPlayer.x * facing.getOffsetX() + toPlayer.z * facing.getOffsetZ() >= 0;
        Direction view = front ? facing : facing.getOpposite();

        // em cima do bloco o jogador cairia para dentro dele
        Box space = new Box(pos).stretch(0, barrel ? 0.2 : 1.2, 0);
        if (client.player.getY() > pos.getY() + 0.4 && client.player.getBoundingBox().intersects(space)) {
            client.player.sendMessage(Text.translatable("handsonvinery.standing"), true);
            return;
        }

        OpenStation old = OPEN.remove(pos);
        if (old != null) old.restore(client.world);
        OpenStation station = new OpenStation(client.world, pos, barrel, facing, view);
        OPEN.put(station.pos, station);
        station.sound(client, true);
        client.player.swingHand(Hand.MAIN_HAND);

        if (barrel) {
            BarrelCameraController camera = new BarrelCameraController(pos, view, 1);
            StationCameraManager.open(new BarrelCameraController(pos, view, room(client, pos, view, camera)));
            client.setScreen(new BarrelInteractionScreen(station));
        } else {
            PressCameraController camera = new PressCameraController(pos, view, 1);
            StationCameraManager.open(new PressCameraController(pos, view, room(client, pos, view, camera)));
            client.setScreen(new PressInteractionScreen(station));
        }
    }

    /** Quanto da distância ideal a câmera consegue usar sem entrar numa parede (0,35 a 1). */
    private static double room(MinecraftClient client, BlockPos pos, Direction view, StationFocus camera) {
        Vec3d from = StationGeometry.local(pos, view, 0.5, barrelTop(client, pos), 0.55);
        Vec3d to = camera.cameraPos();
        var hit = client.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, client.player));
        if (hit.getType() == HitResult.Type.MISS) return 1;
        return MathHelper.clamp((from.distanceTo(hit.getPos()) - 0.15) / from.distanceTo(to), 0.35, 1.0);
    }

    private static double barrelTop(MinecraftClient client, BlockPos pos) {
        return ApplePressAdapter.isPress(client.world.getBlockState(pos)) ? 1.4 : 1.05;
    }

    /** Mudanças de bloco só aqui, fora do desenho do mundo. */
    private static void tickStations(MinecraftClient client) {
        if (client.world == null || client.world != lastWorld) return;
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
        boolean water = hasDissolved(snapshot.items()) || POURS.stream().anyMatch(p -> p.pos.equals(pos));
        return water ? 7 / 16.0 : -1;
    }

    private static String drinkColorKey(BlockPos pos) {
        var snapshot = BARRELS.get(pos);
        return snapshot != null && fill(pos) > 0 ? snapshot.state().juice() : "water";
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
            String drink = JuiceUtil.isJuice(stack) ? JuiceUtil.getJuiceType(stack) : "water";
            long now = System.nanoTime();
            POURS.removeIf(p -> p.pos.equals(station.pos) && p.age(now) < ARRIVE);
            POURS.add(new Pour(station.pos, stack, drink, now));
            return;
        }
        if (!station.barrel) sound(MinecraftClient.getInstance(), station.pos, "plop", 0.4f, 0.8f);
        // pilha já no limite visível: joga de novo um dos pedaços
        List<ItemPhysics.Body> same = station.physics.bodies.stream().filter(b -> b.slot == slot).toList();
        if (same.size() >= pieces(station)) {
            station.physics.bodies.remove(same.get(0));
            station.physics.drop(same.get(0));
        }
    }

    private static int pieces(OpenStation station) {
        return station.barrel ? 3 : 4;
    }

    /** Faz os pedaços soltos acompanharem o inventário e avança a física. */
    private static void simulate(MinecraftClient client, OpenStation station) {
        ItemPhysics physics = station.physics;
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - station.lastPhysics) / 1.0e9);
        station.lastPhysics = now;

        if (station.barrel) {
            float angle = ANGLES.getOrDefault(station.pos, 0f);
            double speed = seconds > 0 ? (angle - station.lastAngle) / seconds : 0;
            station.lastAngle = angle;
            if (turning(station.pos)) {
                physics.swirl += (Math.max(-7, Math.min(7, speed)) - physics.swirl) * Math.min(1, seconds * 8);
            } else { // a correnteza perde metade da força a cada 0,9 s e sobra uma deriva lenta
                physics.swirl = 0.12 + (physics.swirl - 0.12) * Math.pow(0.5, seconds / 0.9);
            }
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
            physics.liquid = station.level;
            // seco: os ingredientes descansam sobre a grade, perto da borda
            physics.floor = station.level < 0 ? 13 / 16.0 : 3 / 16.0;
            physics.stick = station.lift() > 0.6f;
            physics.stickX = Math.cos(angle) * 0.22;
            physics.stickZ = -Math.sin(angle) * 0.22;
        }

        List<ItemStack> items = items(station);
        if (items != null) {
            int first = station.barrel ? 1 : 0;
            int last = station.barrel ? 3 : 1;
            for (int slot = first; slot <= last; slot++) {
                ItemStack stack = items.get(slot);
                boolean loose = !stack.isEmpty() && !(station.barrel && VineryBarrelAdapter.isBottle(stack));
                int wanted = loose ? Math.min(pieces(station), stack.getCount()) : 0;
                int found = 0;
                for (Iterator<ItemPhysics.Body> it = physics.bodies.iterator(); it.hasNext(); ) {
                    ItemPhysics.Body b = it.next();
                    if (b.slot != slot) continue;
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
        }
        physics.update(seconds);

        for (double[] splash : physics.splashes) {
            splash(client, station, splash[0], splash[1], splash[2]);
            sound(client, station.pos, "plop", 0.5f, 0.9f + client.world.random.nextFloat() * 0.2f);
        }
        physics.splashes.clear();
    }

    private static void splash(MinecraftClient client, OpenStation station, double x, double y, double z) {
        Vec3d at = StationGeometry.local(station.pos, station.view, 0.5 + x, y + 0.03, z);
        for (int i = 0; i < 6; i++) {
            client.world.addParticle(ParticleTypes.SPLASH, at.x + (client.world.random.nextDouble() - 0.5) * 0.12,
                    at.y, at.z + (client.world.random.nextDouble() - 0.5) * 0.12, 0, 0, 0);
        }
        RIPPLES.add(new Ripple(station.pos, x, z, System.nanoTime()));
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
        if (!station.barrel) {
            return StationGeometry.local(pos, view, slot == 2 ? 0.3 : 0.7, 0.24, 0.36);
        }
        double y = station.level > 0 ? station.level + 0.08 : 0.94;
        return StationGeometry.local(pos, view, slot == 4 ? 0.23 : 0.77, y, -0.3);
    }

    private static int[] fixedSlots(OpenStation station) {
        return station.barrel ? new int[]{4, 5} : new int[]{2, 3};
    }

    static List<Target> targets(OpenStation station) {
        List<Target> targets = new ArrayList<>();
        List<ItemStack> items = items(station);
        if (items == null) return targets;
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.delay <= 0) targets.add(new Target(b.slot, world(station, b)));
        }
        // a torneira serve o vinho pronto, quando se olha o barril de frente
        if (station.barrel && station.view == station.facing.getOpposite() && !items.get(5).isEmpty()) {
            targets.add(new Target(5, StationGeometry.local(station.pos, station.view, 0.69, 0.56, 0.52)));
        }
        for (int slot : fixedSlots(station)) {
            if (!items.get(slot).isEmpty()) targets.add(new Target(slot, fixedSpot(station, slot)));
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

        stirSound = Math.max(0, stirSound - 0.15f);
        boilSound = Math.max(0, boilSound - 0.15f);
        for (var snapshot : BARRELS.values()) {
            BlockPos pos = snapshot.pos();
            OpenStation station = OPEN.get(pos);
            if (station == null || station.level < 0) continue;
            if (turning(pos)) {
                double a = ANGLES.getOrDefault(pos, 0f);
                splash(client, station, Math.cos(a) * 0.22, station.level, -Math.sin(a) * 0.22);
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
                    RIPPLES.add(new Ripple(pos, x, z, System.nanoTime()));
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
            if (station.barrel) {
                renderBarrel(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.up()));
            } else {
                renderPress(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.offset(station.view)));
            }
        }

        renderFlying(client, world, matrices, consumers);
        renderPours(client, world, matrices, consumers);
        matrices.pop();
    }

    /** Barril sem a tampa, com o líquido, os ingredientes e o graveto lá dentro. */
    private static void renderBarrel(MinecraftClient client, OpenStation station, MatrixStack matrices,
                                     VertexConsumerProvider consumers, int light) {
        BlockPos pos = station.pos;
        model(client, station, matrices, consumers, StationModels.BARREL, light);
        renderLid(client, station, matrices, consumers, light);

        var snapshot = BARRELS.get(pos);
        if (snapshot == null) return;
        double level = station.level;
        float angle = ANGLES.getOrDefault(pos, 0f);
        float yaw = -station.view.asRotation();

        if (level > 0) {
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + level, pos.getZ() + 0.5);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
            liquid(matrices, consumers, 0, 0.375f, 0.4375f, drinkColorKey(pos), light);
            matrices.pop();
            renderRipples(station, matrices, consumers, light);
        } else {
            model(client, station, matrices, consumers, StationModels.BARREL_RACK, light);
        }

        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.delay > 0) continue;
            item(client, matrices, consumers, (ItemStack) b.item, world(station, b),
                    yaw + (float) Math.toDegrees(b.yaw), (float) Math.toDegrees(b.tilt), 0.26f, 0.26f, light);
        }

        for (int slot : fixedSlots(station)) { // garrafa vazia e vinho pronto, nos cantos do fundo
            item(client, matrices, consumers, snapshot.items().get(slot), fixedSpot(station, slot), yaw, 0,
                    0.24f, 0.24f, light);
        }

        // graveto em pé, com a ponta na bebida, inclinado para o lado em que está mexendo
        if (station.lift() > 0.99f) {
            double base = level > 0 ? level : 0.81;
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + base + 0.22, pos.getZ() + 0.5);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
            matrices.translate(Math.cos(angle) * 0.22, 0, -Math.sin(angle) * 0.22);
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees((float) (-Math.cos(angle) * 7)));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees((float) (-Math.sin(angle) * 7)));
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(45)); // o sprite é diagonal
            matrices.scale(0.65f, 0.65f, 0.65f);
            client.getItemRenderer().renderItem(new ItemStack(Items.STICK), ModelTransformationMode.FIXED,
                    light, OverlayTexture.DEFAULT_UV, matrices, consumers, client.world, 0);
            matrices.pop();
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

    /** Anéis que se abrem onde algo caiu ou onde o graveto passa. */
    private static void renderRipples(OpenStation station, MatrixStack matrices, VertexConsumerProvider consumers,
                                      int light) {
        long now = System.nanoTime();
        RIPPLES.removeIf(r -> now - r.start() > 700_000_000L);
        for (Ripple ripple : RIPPLES) {
            if (!ripple.pos().equals(station.pos)) continue;
            float age = (now - ripple.start()) / 700_000_000f;
            float inner = 0.03f + 0.11f * age, outer = inner + 0.02f, alpha = 0.6f * (1 - age);
            Vec3d at = StationGeometry.local(station.pos, station.view, 0.5 + ripple.x(), station.level + 0.004,
                    ripple.z());
            matrices.push();
            matrices.translate(at.x, at.y, at.z);
            VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(LIQUID));
            Matrix4f m = matrices.peek().getPositionMatrix();
            Matrix3f n = matrices.peek().getNormalMatrix();
            for (int i = 0; i < 12; i++) {
                double a = i * Math.PI / 6, b = (i + 1) * Math.PI / 6;
                float ax = (float) Math.cos(a), az = (float) Math.sin(a);
                float bx = (float) Math.cos(b), bz = (float) Math.sin(b);
                vertex(buffer, m, n, ax * inner, 0, az * inner, 0, 0, 1, 1, 1, alpha, light);
                vertex(buffer, m, n, ax * outer, 0, az * outer, 0, 0.03f, 1, 1, 1, alpha, light);
                vertex(buffer, m, n, bx * outer, 0, bz * outer, 1, 0.03f, 1, 1, 1, alpha, light);
                vertex(buffer, m, n, bx * inner, 0, bz * inner, 1, 0, 1, 1, 1, alpha, light);
            }
            matrices.pop();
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
        for (ItemPhysics.Body b : station.physics.bodies) {
            if (b.delay > 0) continue;
            float flatten = (float) Math.min(b.squash, 1 - squash);
            float height = 0.3f * flatten;
            Vec3d at = world(station, b).add(0, height / 2 - b.half * b.squash, 0);
            item(client, matrices, consumers, (ItemStack) b.item, at, yaw, (float) Math.toDegrees(b.tilt),
                    0.3f * (1 + (1 - flatten) * 0.4f), height, light);
        }

        if (mashing > 0 || pressing > 0) { // suco juntando no fundo do cesto
            ItemStack source = pressing > 0 ? snapshot.items().get(1) : fruit;
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + (10.0 + 0.6 * Math.max(mashing, pressing)) / 16.0,
                    pos.getZ() + 0.5);
            liquid(matrices, consumers, 0, 4f / 16f, 4f / 16f, Registries.ITEM.getId(source.getItem()).getPath(), light);
            matrices.pop();
        }

        for (int slot : fixedSlots(station)) { // garrafa e resultado, embaixo da bandeja
            item(client, matrices, consumers, snapshot.items().get(slot), fixedSpot(station, slot), yaw,
                    0, 0.28f, 0.28f, light);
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

    private static float[] color(String juice) {
        if (juice.equals("water")) return new float[]{0.25f, 0.45f, 0.90f};
        if (juice.contains("white")) return new float[]{0.85f, 0.80f, 0.35f};
        if (juice.contains("apple")) return new float[]{0.90f, 0.55f, 0.10f};
        return new float[]{0.60f, 0.08f, 0.28f}; // uva tinta
    }

    private static void liquid(MatrixStack matrices, VertexConsumerProvider consumers, float y, float hx, float hz,
                               String juice, int light) {
        float[] c = color(juice);
        float v0 = (System.nanoTime() / 100_000_000L % 32) / 32f;
        float v1 = v0 + 1f / 32f;
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(LIQUID));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        vertex(buffer, m, n, -hx, y, -hz, 0, v0, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, -hx, y, hz, 0, v1, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, hx, y, hz, 1, v1, c[0], c[1], c[2], 1, light);
        vertex(buffer, m, n, hx, y, -hz, 1, v0, c[0], c[1], c[2], 1, light);
    }

    private static void vertex(VertexConsumer buffer, Matrix4f m, Matrix3f n, float x, float y, float z,
                               float u, float v, float r, float g, float b, float a, int light) {
        buffer.vertex(m, x, y, z).color(r, g, b, a).texture(u, v).overlay(OverlayTexture.DEFAULT_UV)
                .light(light).normal(n, 0, 1, 0).next();
    }
}
