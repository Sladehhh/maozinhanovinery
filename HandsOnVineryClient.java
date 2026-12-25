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
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;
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

    static final Map<BlockPos, HandsOnVineryPackets.BarrelSnapshot> BARRELS = new HashMap<>();
    static final Map<BlockPos, HandsOnVineryPackets.PressSnapshot> PRESSES = new HashMap<>();
    private static final Map<BlockPos, Float> ANGLES = new HashMap<>();
    private static final Map<BlockPos, Long> LAST_TURN = new HashMap<>();
    private static final Map<BlockPos, Long> RECEIVED = new HashMap<>();
    private static final Map<BlockPos, OpenStation> OPEN = new HashMap<>();
    private static final List<Flying> FLYING = new ArrayList<>();
    private static World lastWorld;
    private static int ticks;

    private record Flying(BlockPos pos, int slot, ItemStack stack, long start) {}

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
                FLYING.add(new Flying(pos, zone, stack, System.nanoTime()));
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
            StationCameraManager.open(new BarrelCameraController(pos, view));
            client.setScreen(new BarrelInteractionScreen(station));
        } else {
            StationCameraManager.open(new PressCameraController(pos, view));
            client.setScreen(new PressInteractionScreen(station));
        }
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

    private static double liquidLevel(BlockPos pos) {
        return 0.52 + 0.40 * fill(pos);
    }

    /** Onde o item de cada slot fica, dentro do bloco. Usado para desenhar e para clicar. */
    static Vec3d spot(OpenStation station, int slot) {
        BlockPos pos = station.pos;
        Direction view = station.view;
        if (!station.barrel) {
            return switch (slot) {
                case 0 -> StationGeometry.local(pos, view, 0.5, 0.75, 0.07);
                case 1 -> StationGeometry.local(pos, view, 0.5, 0.73, -0.12);
                case 2 -> StationGeometry.local(pos, view, 0.3, 0.24, 0.36);
                default -> StationGeometry.local(pos, view, 0.7, 0.24, 0.36);
            };
        }
        double y = liquidLevel(pos) + 0.02;
        if (slot >= 1 && slot <= 3) { // ingredientes giram junto com a mistura
            double a = ANGLES.getOrDefault(pos, 0f) + (slot - 1) * Math.PI * 2 / 3;
            return StationGeometry.local(pos, view, 0.5 + Math.cos(a) * 0.17, y, -Math.sin(a) * 0.17);
        }
        return switch (slot) {
            case 0 -> StationGeometry.local(pos, view, 0.5, y + 0.08, -0.22);
            case 4 -> StationGeometry.local(pos, view, 0.29, y + 0.08, 0.2);
            default -> StationGeometry.local(pos, view, 0.71, y + 0.08, 0.2);
        };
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

        for (var snapshot : BARRELS.values()) {
            BlockPos pos = snapshot.pos();
            if (!OPEN.containsKey(pos) || snapshot.state().fluid() <= 0) continue;
            double x = pos.getX() + 0.5 + (world.random.nextDouble() - 0.5) * 0.45;
            double z = pos.getZ() + 0.5 + (world.random.nextDouble() - 0.5) * 0.45;
            double y = pos.getY() + liquidLevel(pos) + 0.03;
            if (snapshot.state().time() > 0) world.addParticle(ParticleTypes.BUBBLE_POP, x, y, z, 0, 0.01, 0);
            if (turning(pos)) world.addParticle(ParticleTypes.SPLASH, x, y, z, 0, 0, 0);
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
            if (station.barrel) {
                renderBarrel(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.up()));
            } else {
                renderPress(client, station, matrices, consumers,
                        WorldRenderer.getLightmapCoordinates(world, pos.offset(station.view)));
            }
        }

        renderFlying(client, world, matrices, consumers);
        matrices.pop();
    }

    /** Barril sem a tampa, com o líquido, os ingredientes e a colher lá dentro. */
    private static void renderBarrel(MinecraftClient client, OpenStation station, MatrixStack matrices,
                                     VertexConsumerProvider consumers, int light) {
        BlockPos pos = station.pos;
        model(client, station, matrices, consumers, StationModels.BARREL, light);

        float lift = station.lift();
        if (lift < 0.999f) { // a tampa sobe, vai para trás e sai de cena
            float up = Math.min(1f, lift * 2) * 0.3f;
            float back = Math.max(0f, (lift - 0.4f) / 0.6f) * 0.8f;
            matrices.push();
            matrices.translate(-station.view.getOffsetX() * back, up, -station.view.getOffsetZ() * back);
            model(client, station, matrices, consumers, StationModels.BARREL_LID, light);
            matrices.pop();
        }

        var snapshot = BARRELS.get(pos);
        if (snapshot == null) return;
        double level = liquidLevel(pos);
        float angle = ANGLES.getOrDefault(pos, 0f);

        if (fill(pos) > 0) {
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + level, pos.getZ() + 0.5);
            liquid(matrices, consumers, 0, 5f / 16f, snapshot.state().juice(), light);
            matrices.pop();
        }

        for (int slot = 0; slot < snapshot.items().size(); slot++) {
            boolean floating = slot >= 1 && slot <= 3;
            float turnY = floating ? (float) Math.toDegrees(angle) + slot * 120 : -station.view.asRotation();
            double bob = floating ? Math.sin(System.nanoTime() / 4.0e8 + slot * 2) * 0.008 : 0;
            item(client, matrices, consumers, snapshot.items().get(slot), spot(station, slot).add(0, bob, 0),
                    turnY, floating, 0.22f, 0.22f, light);
        }

        // colher de pau acompanhando o movimento do mouse
        if (lift > 0.6f) {
            matrices.push();
            matrices.translate(pos.getX() + 0.5 + Math.cos(angle) * 0.14, pos.getY() + level + 0.2,
                    pos.getZ() + 0.5 - Math.sin(angle) * 0.14);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotation(angle));
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(135));
            matrices.scale(0.45f, 0.45f, 0.45f);
            client.getItemRenderer().renderItem(new ItemStack(Items.WOODEN_SHOVEL), ModelTransformationMode.FIXED,
                    light, OverlayTexture.DEFAULT_UV, matrices, consumers, client.world, 0);
            matrices.pop();
        }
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

        if (snapshot == null) return;
        float yaw = -station.view.asRotation();
        float squash = Math.max(mashing, pressing) * 0.6f + 0.12f * pulse;

        ItemStack fruit = snapshot.items().get(0);
        double[][] places = {{0.39, 0.05}, {0.61, 0.05}, {0.5, 0.14}};
        for (int i = 0; i < Math.min(places.length, fruit.getCount()); i++) {
            squashed(client, matrices, consumers, fruit,
                    StationGeometry.local(pos, station.view, places[i][0], 0.625, places[i][1]), yaw, squash, light);
        }
        squashed(client, matrices, consumers, snapshot.items().get(1),
                StationGeometry.local(pos, station.view, 0.5, 0.625, -0.12), yaw, squash, light);

        if (mashing > 0 || pressing > 0) { // suco juntando no fundo do cesto
            ItemStack source = pressing > 0 ? snapshot.items().get(1) : fruit;
            matrices.push();
            matrices.translate(pos.getX() + 0.5, pos.getY() + (10.0 + 0.6 * Math.max(mashing, pressing)) / 16.0,
                    pos.getZ() + 0.5);
            liquid(matrices, consumers, 0, 4f / 16f, Registries.ITEM.getId(source.getItem()).getPath(), light);
            matrices.pop();
        }

        for (int slot = 2; slot <= 3; slot++) { // garrafa e resultado, embaixo da bandeja
            item(client, matrices, consumers, snapshot.items().get(slot), spot(station, slot), yaw,
                    false, 0.28f, 0.28f, light);
        }
    }

    private static void squashed(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                 ItemStack stack, Vec3d floor, float yaw, float squash, int light) {
        float height = 0.34f * (1 - squash);
        item(client, matrices, consumers, stack, floor.add(0, height / 2, 0), yaw, false,
                0.34f * (1 + squash * 0.4f), height, light);
    }

    private static void item(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                             ItemStack stack, Vec3d at, float yawDegrees, boolean flat,
                             float width, float height, int light) {
        if (stack.isEmpty()) return;
        matrices.push();
        matrices.translate(at.x, at.y, at.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yawDegrees));
        if (flat) matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90));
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
            Vec3d to = spot(station, f.slot());
            Vec3d from = to.add(station.view.getOffsetX() * 0.7, 0.7, station.view.getOffsetZ() * 0.7);
            double t = (double) (now - f.start()) / FLY_NANOS;
            Vec3d at = from.lerp(to, t).add(0, Math.sin(Math.PI * t) * 0.3, 0);
            item(client, matrices, consumers, f.stack(), at, -station.view.asRotation(), false, 0.3f, 0.3f,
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
                vertex(buffer, m, n, quad[o], quad[o + 1], quad[o + 2], u, v, shade, shade, shade, light);
            }
        }
        matrices.pop();
    }

    private static void liquid(MatrixStack matrices, VertexConsumerProvider consumers, float y, float h,
                               String juice, int light) {
        float r = 0.60f, g = 0.08f, b = 0.28f; // uva tinta
        if (juice.contains("white")) {
            r = 0.85f;
            g = 0.80f;
            b = 0.35f;
        } else if (juice.contains("apple")) {
            r = 0.90f;
            g = 0.55f;
            b = 0.10f;
        }
        float v0 = (System.nanoTime() / 100_000_000L % 32) / 32f;
        float v1 = v0 + 1f / 32f;
        VertexConsumer buffer = consumers.getBuffer(RenderLayer.getEntityTranslucent(LIQUID));
        Matrix4f m = matrices.peek().getPositionMatrix();
        Matrix3f n = matrices.peek().getNormalMatrix();
        vertex(buffer, m, n, -h, y, -h, 0, v0, r, g, b, light);
        vertex(buffer, m, n, -h, y, h, 0, v1, r, g, b, light);
        vertex(buffer, m, n, h, y, h, 1, v1, r, g, b, light);
        vertex(buffer, m, n, h, y, -h, 1, v0, r, g, b, light);
    }

    private static void vertex(VertexConsumer buffer, Matrix4f m, Matrix3f n, float x, float y, float z,
                               float u, float v, float r, float g, float b, int light) {
        buffer.vertex(m, x, y, z).color(r, g, b, 1f).texture(u, v).overlay(OverlayTexture.DEFAULT_UV)
                .light(light).normal(n, 0, 1, 0).next();
    }
}
