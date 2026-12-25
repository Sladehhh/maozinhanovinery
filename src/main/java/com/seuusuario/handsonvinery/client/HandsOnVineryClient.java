package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.Blocks;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.*;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.satisfy.vinery.core.block.ApplePressBlock;

import java.util.HashMap;
import java.util.Map;

public class HandsOnVineryClient implements ClientModInitializer {
    static final double CRANK_HEIGHT = 1.93;
    static final Map<BlockPos, HandsOnVineryPackets.BarrelSnapshot> BARRELS = new HashMap<>();
    static final Map<BlockPos, HandsOnVineryPackets.PressSnapshot> PRESSES = new HashMap<>();
    private static final Map<BlockPos, Float> CRANKS = new HashMap<>();
    private static World lastWorld;

    static void turnCrank(BlockPos pos, float radians) {
        CRANKS.merge(pos, radians, Float::sum);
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
            });
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            clear();
            StationCameraManager.reset();
        }));
        WorldRenderEvents.AFTER_ENTITIES.register(HandsOnVineryClient::render);
    }

    private static void clear() {
        BARRELS.clear();
        PRESSES.clear();
        CRANKS.clear();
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
        var state = client.world.getBlockState(pos);
        if (VineryBarrelAdapter.isBarrel(state)) {
            Direction facing = state.get(HorizontalFacingBlock.FACING);
            StationCameraManager.open(new BarrelCameraController(pos, facing));
            client.setScreen(new BarrelInteractionScreen(pos, facing));
        } else if (ApplePressAdapter.isPress(state)) {
            Direction facing = state.get(ApplePressBlock.FACING);
            StationCameraManager.open(new PressCameraController(pos, facing));
            client.setScreen(new PressInteractionScreen(pos, facing));
        }
    }

    private static boolean near(Vec3d camera, BlockPos pos) {
        return camera.squaredDistanceTo(pos.toCenterPos()) < 256;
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

        BARRELS.values().forEach(snapshot -> {
            BlockPos pos = snapshot.pos();
            var block = world.getBlockState(pos);
            if (!near(camera, pos) || !VineryBarrelAdapter.isBarrel(block)) return;
            Direction facing = block.get(HorizontalFacingBlock.FACING);
            int light = WorldRenderer.getLightmapCoordinates(world, pos.offset(facing));
            for (BarrelZone zone : BarrelZone.values()) {
                renderItem(client, matrices, consumers, snapshot.items().get(zone.slot),
                        StationGeometry.local(pos, facing, zone.u, zone.y, 0.54), facing, light);
            }
            var s = snapshot.state();
            bar(matrices, consumers, pos, facing, 0.93, s.fluid(), s.maxFluid(), 0.75f, 0.15f, 0.4f);
            bar(matrices, consumers, pos, facing, 0.08, s.time(), s.maxTime(), 0.95f, 0.7f, 0.2f);
            if (client.currentScreen instanceof BarrelInteractionScreen screen && screen.pos().equals(pos)) {
                for (BarrelZone zone : BarrelZone.values()) {
                    outline(matrices, consumers, zone.box(pos, facing), zone == screen.hovered());
                }
            }
        });

        PRESSES.values().forEach(snapshot -> {
            BlockPos pos = snapshot.pos();
            var block = world.getBlockState(pos);
            if (!near(camera, pos) || !ApplePressAdapter.isPress(block)) return;
            Direction facing = block.get(ApplePressBlock.FACING);
            int light = WorldRenderer.getLightmapCoordinates(world, pos.offset(facing));
            for (ApplePressZone zone : ApplePressZone.values()) {
                if (zone.slot < 0) continue;
                Box box = zone.box(pos, facing);
                // item um pouco à frente do centro da zona, para não ficar dentro do modelo
                Vec3d at = box.getCenter().add(facing.getOffsetX() * 0.08, 0, facing.getOffsetZ() * 0.08);
                renderItem(client, matrices, consumers, snapshot.items().get(zone.slot), at, facing, light);
            }
            renderCrank(client, matrices, consumers, pos, facing,
                    CRANKS.getOrDefault(pos, 0f), WorldRenderer.getLightmapCoordinates(world, pos.up(2)));
            if (client.currentScreen instanceof PressInteractionScreen screen && screen.pos().equals(pos)) {
                for (ApplePressZone zone : ApplePressZone.values()) {
                    outline(matrices, consumers, zone.box(pos, facing), zone == screen.hovered());
                }
            }
        });
        matrices.pop();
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

    private static void renderCrank(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                                    BlockPos pos, Direction facing, float angle, int light) {
        Vec3d axis = StationGeometry.local(pos, facing, 0.5, CRANK_HEIGHT, 0);
        matrices.push();
        matrices.translate(axis.x, axis.y, axis.z);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotation(angle));
        cube(client, matrices, consumers, 0, 0, 0, 0.70f, 0.07f, 0.07f, light);
        cube(client, matrices, consumers, -0.32f, 0.08f, 0, 0.07f, 0.12f, 0.07f, light);
        cube(client, matrices, consumers, 0.32f, 0.08f, 0, 0.07f, 0.12f, 0.07f, light);
        matrices.pop();
    }

    private static void cube(MinecraftClient client, MatrixStack matrices, VertexConsumerProvider consumers,
                             float x, float y, float z, float sx, float sy, float sz, int light) {
        matrices.push();
        matrices.translate(x - sx / 2, y - sy / 2, z - sz / 2);
        matrices.scale(sx, sy, sz);
        client.getBlockRenderManager().renderBlockAsEntity(Blocks.STRIPPED_SPRUCE_WOOD.getDefaultState(),
                matrices, consumers, light, OverlayTexture.DEFAULT_UV);
        matrices.pop();
    }

    private static void bar(MatrixStack matrices, VertexConsumerProvider consumers, BlockPos pos, Direction facing,
                            double y, int value, int max, float r, float g, float b) {
        if (value <= 0 || max <= 0) return;
        double f = Math.min(1.0, (double) value / max);
        VertexConsumer lines = consumers.getBuffer(RenderLayer.getLines());
        WorldRenderer.drawBox(matrices, lines, StationGeometry.box(pos, facing, 0.2, y, 0.51, 0.8, y + 0.04, 0.52),
                0.2f, 0.2f, 0.2f, 0.8f);
        WorldRenderer.drawBox(matrices, lines,
                StationGeometry.box(pos, facing, 0.2, y + 0.01, 0.512, 0.2 + 0.6 * f, y + 0.03, 0.525), r, g, b, 1f);
    }

    private static void outline(MatrixStack matrices, VertexConsumerProvider consumers, Box box, boolean hovered) {
        WorldRenderer.drawBox(matrices, consumers.getBuffer(RenderLayer.getLines()), box,
                1f, hovered ? 0.85f : 1f, hovered ? 0.2f : 1f, hovered ? 1f : 0.3f);
    }
}
