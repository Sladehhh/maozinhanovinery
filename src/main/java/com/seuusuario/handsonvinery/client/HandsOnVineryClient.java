package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ItemStackParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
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
    private static final List<Flying> FLYING = new ArrayList<>();
    private static World lastWorld;
    private static int ticks;

    private record Flying(BlockPos pos, boolean barrel, int zone, ItemStack stack, long start) {}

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
            boolean barrel = buf.readBoolean();
            int zone = buf.readVarInt();
            ItemStack stack = buf.readItemStack();
            client.execute(() -> {
                checkWorld(client.world);
                FLYING.add(new Flying(pos, barrel, zone, stack, System.nanoTime()));
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            clear();
            StationCameraManager.reset();
        }));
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
        if (VineryBarrelAdapter.isBarrel(state)) {
            Direction facing = state.get(HorizontalFacingBlock.FACING);
            boolean openTop = client.world.getBlockState(pos.up()).isAir();
            double top = MathHelper.clamp(state.getOutlineShape(client.world, pos).getMax(Direction.Axis.Y), 0.5, 1.0);
            StationCameraManager.open(new BarrelCameraController(pos, facing, openTop));
            client.setScreen(new BarrelInteractionScreen(pos, facing, openTop, top));
        } else if (ApplePressAdapter.isPress(state)) {
            Direction facing = state.get(ApplePressBlock.FACING);
            StationCameraManager.open(new PressCameraController(pos, facing));
            client.setScreen(new PressInteractionScreen(pos, facing));
        }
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
            if (!(client.currentScreen instanceof BarrelInteractionScreen screen) || !screen.pos().equals(pos)
                    || !screen.open() || snapshot.state().fluid() <= 0) continue;
            double x = pos.getX() + 0.5 + (world.random.nextDouble() - 0.5) * 0.5;
            double z = pos.getZ() + 0.5 + (world.random.nextDouble() - 0.5) * 0.5;
            double y = pos.getY() + screen.top() + 0.08;
            if (snapshot.state().time() > 0) world.addParticle(ParticleTypes.BUBBLE_POP, x, y, z, 0, 0.01, 0);
            if (turning(pos)) world.addParticle(ParticleTypes.SPLASH, x, y, z, 0, 0, 0);
        }

        for (var snapshot : PRESSES.values()) {
            BlockPos pos = snapshot.pos();
            BlockState block = world.getBlockState(pos);
            if (!near(eye, pos) || !ApplePressAdapter.isPress(block)) continue;
            Direction facing = block.get(ApplePressBlock.FACING);
            var s = snapshot.state();
            double u = 0.4 + world.random.nextDouble() * 0.2;
            if (s.progress1() > 0) {
                Vec3d at = StationGeometry.local(pos, facing, u, 1.0, 0.5);
                world.addParticle(new DustParticleEffect(new Vector3f(0.85f, 0.45f, 0.08f), 0.7f), at.x, at.y, at.z, 0, -0.1, 0);
                ItemStack fruit = snapshot.items().get(ApplePressZone.INPUT.slot);
                if (turning(pos) && !fruit.isEmpty()) {
                    world.addParticle(new ItemStackParticleEffect(ParticleTypes.ITEM, fruit), at.x, at.y + 0.15, at.z,
                            (world.random.nextDouble() - 0.5) * 0.1, 0.08, (world.random.nextDouble() - 0.5) * 0.1);
                }
            }
            if (s.progress2() > 0) {
                Vec3d at = StationGeometry.local(pos, facing, u, 0.55, 0.5);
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

        for (var snapshot : BARRELS.values()) {
            BlockPos pos = snapshot.pos();
            BlockState block = world.getBlockState(pos);
            if (!near(camera, pos) || !VineryBarrelAdapter.isBarrel(block)) continue;
            Direction facing = block.get(HorizontalFacingBlock.FACING);
            int light = WorldRenderer.getLightmapCoordinates(world, pos.offset(facing));
            BarrelInteractionScreen screen = client.currentScreen instanceof BarrelInteractionScreen s
                    && s.pos().equals(pos) ? s : null;
            boolean opened = screen != null && screen.open();
            for (BarrelZone zone : BarrelZone.values()) {
                if (screen != null && !screen.visible(zone)) continue;
                renderItem(client, matrices, consumers, snapshot.items().get(zone.slot),
                        StationGeometry.local(pos, facing, zone.u, zone.y, 0.54), facing, light);
            }
            if (opened) {
                renderInside(client, matrices, consumers, snapshot, screen.top(),
                        WorldRenderer.getLightmapCoordinates(world, pos.up()));
            }
            if (screen != null) {
                ItemStack held = screen.heldStack();
                var inventory = new SimpleInventory(snapshot.items().stream().map(ItemStack::copy).toArray(ItemStack[]::new));
                for (BarrelZone zone : BarrelZone.values()) {
                    if (!screen.visible(zone)) continue;
                    if (!held.isEmpty() && VineryBarrelAdapter.canInsert(world, inventory, zone, held, snapshot.state())) {
                        outline(matrices, consumers, zone.box(pos, facing), 0.3f, 1f, 0.3f);
                    } else if (zone == screen.hovered()) {
                        outline(matrices, consumers, zone.box(pos, facing), 1f, 0.85f, 0.3f);
                    }
                }
            }
        }

        for (var snapshot : PRESSES.values()) {
            BlockPos pos = snapshot.pos();
            BlockState block = world.getBlockState(pos);
            if (!near(camera, pos) || !ApplePressAdapter.isPress(block)) continue;
            Direction facing = block.get(ApplePressBlock.FACING);
            int light = WorldRenderer.getLightmapCoordinates(world, pos.offset(facing));
            var s = snapshot.state();
            for (ApplePressZone zone : ApplePressZone.values()) {
                // item um pouco à frente do centro da zona, para não ficar dentro do modelo
                Vec3d at = zone.box(pos, facing).getCenter().add(facing.getOffsetX() * 0.08, 0, facing.getOffsetZ() * 0.08);
                ItemStack stack = snapshot.items().get(zone.slot);
                if (zone == ApplePressZone.INPUT) {
                    renderSquashed(client, matrices, consumers, stack, at, facing, light,
                            progress(pos, s.progress1(), s.max1()), turning(pos));
                } else {
                    renderItem(client, matrices, consumers, stack, at, facing, light);
                }
            }
            if (client.currentScreen instanceof PressInteractionScreen screen && screen.pos().equals(pos)) {
                ItemStack held = screen.heldStack();
                for (ApplePressZone zone : ApplePressZone.values()) {
                    if (!held.isEmpty() && ApplePressAdapter.canInsert(world, zone, held)) {
                        outline(matrices, consumers, zone.box(pos, facing), 0.3f, 1f, 0.3f);
                    } else if (zone == screen.hovered()) {
                        outline(matrices, consumers, zone.box(pos, facing), 1f, 0.85f, 0.3f);
                    }
                }
            }
        }

        renderFlying(client, world, matrices, consumers, camera);
        matrices.pop();
    }

    /** Interior do barril: borda, líquido animado, ingredientes boiando e colher. */
    private static void renderInside(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                     HandsOnVineryPackets.BarrelSnapshot snapshot, double top, int light) {
        BlockPos pos = snapshot.pos();
        var state = snapshot.state();
        float angle = ANGLES.getOrDefault(pos, 0f);
        double time = System.nanoTime() / 1.0e9;

        matrices.push();
        matrices.translate(pos.getX() + 0.5, pos.getY() + top, pos.getZ() + 0.5);
        Block wood = Blocks.STRIPPED_SPRUCE_WOOD;
        cube(client, matrices, consumers, Blocks.STRIPPED_DARK_OAK_WOOD, 0, 0.004f, 0, 0.68f, 0.006f, 0.68f, light);
        cube(client, matrices, consumers, wood, 0, 0.04f, -0.37f, 0.80f, 0.08f, 0.06f, light);
        cube(client, matrices, consumers, wood, 0, 0.04f, 0.37f, 0.80f, 0.08f, 0.06f, light);
        cube(client, matrices, consumers, wood, -0.37f, 0.04f, 0, 0.06f, 0.08f, 0.68f, light);
        cube(client, matrices, consumers, wood, 0.37f, 0.04f, 0, 0.06f, 0.08f, 0.68f, light);

        float fill = state.maxFluid() <= 0 ? 0 : Math.min(1f, (float) state.fluid() / state.maxFluid());
        float level = 0.012f + 0.045f * fill;
        if (fill > 0) liquid(matrices, consumers, level, state.juice(), light);

        for (int i = 0; i < 3; i++) {
            ItemStack stack = snapshot.items().get(i + 1);
            if (stack.isEmpty()) continue;
            double a = angle + i * Math.PI * 2 / 3;
            matrices.push();
            matrices.translate(Math.cos(a) * 0.18, level + 0.015 + Math.sin(time * 2 + i * 2) * 0.008, -Math.sin(a) * 0.18);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotation((float) a));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(90));
            matrices.scale(0.24f, 0.24f, 0.24f);
            client.getItemRenderer().renderItem(stack, ModelTransformationMode.FIXED, light, OverlayTexture.DEFAULT_UV,
                    matrices, consumers, client.world, 0);
            matrices.pop();
        }

        // colher de pau acompanhando o movimento do mouse
        matrices.push();
        matrices.translate(Math.cos(angle) * 0.16, 0.22, -Math.sin(angle) * 0.16);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotation(angle));
        matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(135));
        matrices.scale(0.45f, 0.45f, 0.45f);
        client.getItemRenderer().renderItem(new ItemStack(Items.WOODEN_SHOVEL), ModelTransformationMode.FIXED, light,
                OverlayTexture.DEFAULT_UV, matrices, consumers, client.world, 0);
        matrices.pop();
        matrices.pop();
    }

    private static void liquid(MatrixStack matrices, VertexConsumerProvider consumers, float y, String juice, int light) {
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
        float h = 0.34f;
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

    /** Fruta empilhada que vai sendo amassada conforme a prensagem avança. */
    private static void renderSquashed(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                       ItemStack stack, Vec3d at, Direction facing, int light,
                                       float progress, boolean turning) {
        if (stack.isEmpty()) return;
        float squash = progress * 0.7f;
        if (turning) squash = Math.min(0.85f, squash + 0.12f * (float) Math.abs(Math.sin(System.nanoTime() / 6.0e7)));
        for (int i = 0; i < Math.min(3, stack.getCount()); i++) {
            double side = i == 0 ? 0 : i == 1 ? -0.13 : 0.13;
            matrices.push();
            matrices.translate(at.x, at.y - squash * 0.12, at.z);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-facing.asRotation()));
            matrices.translate(side, 0, -i * 0.01);
            matrices.scale(0.5f * (1 + squash * 0.6f), 0.5f * (1 - squash), 0.5f * (1 + squash * 0.6f));
            client.getItemRenderer().renderItem(stack, ModelTransformationMode.GROUND, light, OverlayTexture.DEFAULT_UV,
                    matrices, consumers, client.world, 0);
            matrices.pop();
        }
    }

    private static void renderFlying(MinecraftClient client, World world, MatrixStack matrices,
                                     VertexConsumerProvider consumers, Vec3d camera) {
        long now = System.nanoTime();
        FLYING.removeIf(f -> now - f.start() >= FLY_NANOS);
        for (Flying f : FLYING) {
            BlockPos pos = f.pos();
            BlockState block = world.getBlockState(pos);
            if (!near(camera, pos)) continue;
            Direction facing;
            Vec3d to;
            if (f.barrel() && VineryBarrelAdapter.isBarrel(block)) {
                facing = block.get(HorizontalFacingBlock.FACING);
                BarrelZone zone = BarrelZone.values()[f.zone()];
                boolean intoLiquid = zone.slot >= 1 && zone.slot <= 3 && world.getBlockState(pos.up()).isAir();
                to = intoLiquid ? StationGeometry.local(pos, facing, 0.5, 1.02, 0)
                        : StationGeometry.local(pos, facing, zone.u, zone.y, 0.54);
            } else if (!f.barrel() && ApplePressAdapter.isPress(block)) {
                facing = block.get(ApplePressBlock.FACING);
                to = ApplePressZone.values()[f.zone()].box(pos, facing).getCenter();
            } else {
                continue;
            }
            double t = (double) (now - f.start()) / FLY_NANOS;
            Vec3d from = to.add(facing.getOffsetX() * 0.8, 0.5, facing.getOffsetZ() * 0.8);
            Vec3d at = from.lerp(to, t).add(0, Math.sin(Math.PI * t) * 0.35, 0);
            renderItem(client, matrices, consumers, f.stack(), at, facing,
                    WorldRenderer.getLightmapCoordinates(world, pos.up()));
        }
    }

    private static void renderItem(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                   ItemStack stack, Vec3d at, Direction facing, int light) {
        if (stack.isEmpty()) return;
        matrices.push();
        matrices.translate(at.x, at.y, at.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-facing.asRotation()));
        matrices.scale(0.5f, 0.5f, 0.5f);
        client.getItemRenderer().renderItem(stack, ModelTransformationMode.GROUND, light, OverlayTexture.DEFAULT_UV,
                matrices, consumers, client.world, 0);
        matrices.pop();
    }

    private static void cube(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers, Block block,
                             float x, float y, float z, float sx, float sy, float sz, int light) {
        matrices.push();
        matrices.translate(x - sx / 2, y - sy / 2, z - sz / 2);
        matrices.scale(sx, sy, sz);
        client.getBlockRenderManager().renderBlockAsEntity(block.getDefaultState(),
                matrices, consumers, light, OverlayTexture.DEFAULT_UV);
        matrices.pop();
    }

    private static void outline(MatrixStack matrices, VertexConsumerProvider consumers, Box box,
                                float r, float g, float b) {
        WorldRenderer.drawBox(matrices, consumers.getBuffer(RenderLayer.getLines()), box, r, g, b, 0.9f);
    }
}
