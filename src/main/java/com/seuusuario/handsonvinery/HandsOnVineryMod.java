package com.seuusuario.handsonvinery;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.satisfy.vinery.core.block.entity.ApplePressBlockEntity;
import net.satisfy.vinery.core.block.entity.FermentationBarrelBlockEntity;

import java.util.*;
import java.util.function.Consumer;

public class HandsOnVineryMod implements ModInitializer {
    public static final String MOD_ID = "handsonvinery";
    private static final int CRANK_BONUS_TICKS = 12;
    private static final long CRANK_COOLDOWN_NANOS = 95_000_000L;
    private static final double REACH_SQUARED = 36.0;

    /** Definido pelo cliente para abrir a estação sem referenciar classes client-only aqui. */
    public static Consumer<BlockPos> clientOpener = pos -> {};

    /** Estações carregadas -> quantidade anterior de produtos (para detectar conclusão). */
    private final Map<BlockEntity, Integer> stations = new LinkedHashMap<>();
    private final Map<UUID, Long> lastCrank = new HashMap<>();
    private int ticks;

    @Override
    public void onInitialize() {
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            BlockState state = world.getBlockState(hit.getBlockPos());
            boolean barrel = VineryBarrelAdapter.isBarrel(state);
            if (!barrel && !ApplePressAdapter.isPress(state)) return ActionResult.PASS;
            // Shift mantém o comportamento nativo (ex.: esvaziar o barril)
            if (player.isSneaking() || player.isSpectator()) return ActionResult.PASS;
            BlockPos pos = barrel ? hit.getBlockPos() : ApplePressAdapter.resolveBasePos(state, hit.getBlockPos());
            if (world.isClient) {
                clientOpener.accept(pos);
            } else if (player instanceof ServerPlayerEntity serverPlayer) {
                BlockEntity be = world.getBlockEntity(pos);
                if (be != null) sync(serverPlayer, be);
            }
            return ActionResult.SUCCESS;
        });

        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((be, world) -> {
            if (isStation(be)) stations.put(be, -1);
        });
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((be, world) -> stations.remove(be));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            stations.clear();
            lastCrank.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(this::tick);

        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.ZONE_CLICK, (server, player, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            int zone = buf.readVarInt();
            boolean insert = buf.readBoolean();
            server.execute(() -> handleBarrelClick(player, pos, zone, insert));
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.PRESS_ZONE_CLICK, (server, player, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            int zone = buf.readVarInt();
            boolean insert = buf.readBoolean();
            server.execute(() -> handlePressClick(player, pos, zone, insert));
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.PRESS_CRANK, (server, player, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            server.execute(() -> handlePressCrank(player, pos));
        });
    }

    private static boolean isStation(BlockEntity be) {
        return be instanceof FermentationBarrelBlockEntity || be instanceof ApplePressBlockEntity;
    }

    private static void sync(ServerPlayerEntity player, BlockEntity be) {
        if (be instanceof FermentationBarrelBlockEntity) HandsOnVineryPackets.sendBarrel(player, be);
        else if (be instanceof ApplePressBlockEntity) HandsOnVineryPackets.sendPress(player, be);
    }

    private static void syncAll(BlockEntity be) {
        for (ServerPlayerEntity player : PlayerLookup.tracking(be)) sync(player, be);
    }

    private void tick(MinecraftServer server) {
        if (++ticks % 20 != 0) return;
        for (Map.Entry<BlockEntity, Integer> entry : stations.entrySet()) {
            BlockEntity be = entry.getKey();
            if (be.isRemoved() || !(be.getWorld() instanceof ServerWorld world)) continue;
            boolean barrel = be instanceof FermentationBarrelBlockEntity;
            int output = ((Inventory) be).getStack(barrel ? VineryBarrelAdapter.SLOT_OUTPUT : ApplePressAdapter.SLOT_OUTPUT).getCount();
            if (entry.getValue() >= 0 && output > entry.getValue()) {
                BlockPos pos = be.getPos();
                world.playSound(null, pos, barrel ? SoundEvents.BLOCK_BREWING_STAND_BREW : SoundEvents.BLOCK_HONEY_BLOCK_PLACE,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                world.spawnParticles(ParticleTypes.HAPPY_VILLAGER, pos.getX() + 0.5, pos.getY() + (barrel ? 1.15 : 1.6),
                        pos.getZ() + 0.5, 12, 0.35, 0.2, 0.35, 0.0);
            }
            entry.setValue(output);
            syncAll(be);
        }
    }

    private static boolean canReach(ServerPlayerEntity player, BlockPos pos) {
        return !player.isSpectator() && player.isAlive()
                && player.getEyePos().squaredDistanceTo(pos.toCenterPos()) <= REACH_SQUARED
                && player.getServerWorld().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                && player.getServerWorld().canPlayerModifyAt(player, pos)
                && player.canModifyBlocks();
    }

    private void handleBarrelClick(ServerPlayerEntity player, BlockPos pos, int ordinal, boolean insert) {
        if (ordinal < 0 || ordinal >= BarrelZone.values().length || !canReach(player, pos)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof FermentationBarrelBlockEntity be)) return;
        BarrelZone zone = BarrelZone.values()[ordinal];
        Inventory inv = (Inventory) be;
        boolean changed;
        if (!insert || zone == BarrelZone.OUTPUT_WINE) {
            changed = extract(player, inv, zone.slot);
        } else {
            changed = VineryBarrelAdapter.canInsert(world, inv, zone, player.getMainHandStack(), VineryBarrelStateReader.read(be))
                    && insertOne(player, inv, zone.slot);
        }
        finish(be, changed, insert ? SoundEvents.ITEM_BOTTLE_EMPTY : SoundEvents.ENTITY_ITEM_PICKUP);
    }

    private void handlePressClick(ServerPlayerEntity player, BlockPos pos, int ordinal, boolean insert) {
        if (ordinal < 0 || ordinal >= ApplePressZone.values().length || !canReach(player, pos)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof ApplePressBlockEntity be)) return;
        ApplePressZone zone = ApplePressZone.values()[ordinal];
        if (zone == ApplePressZone.CRANK) return;
        Inventory inv = (Inventory) be;
        boolean changed;
        if (!insert || zone == ApplePressZone.OUTPUT) {
            changed = extract(player, inv, zone.slot);
        } else {
            changed = ApplePressAdapter.canInsert(world, zone, player.getMainHandStack()) && insertOne(player, inv, zone.slot);
        }
        finish(be, changed, insert ? SoundEvents.ENTITY_ITEM_FRAME_ADD_ITEM : SoundEvents.ENTITY_ITEM_PICKUP);
    }

    private static void finish(BlockEntity be, boolean changed, SoundEvent sound) {
        if (changed) {
            be.markDirty();
            be.getWorld().playSound(null, be.getPos(), sound, SoundCategory.BLOCKS, 0.7f, 1.0f);
        }
        // reenvia mesmo sem mudança para corrigir qualquer estado antigo no cliente
        syncAll(be);
    }

    private static boolean extract(PlayerEntity player, Inventory inv, int slot) {
        if (inv.getStack(slot).isEmpty()) return false;
        ItemStack removed = inv.removeStack(slot);
        player.getInventory().offerOrDrop(removed);
        return true;
    }

    private static boolean insertOne(PlayerEntity player, Inventory inv, int slot) {
        ItemStack held = player.getMainHandStack();
        if (held.isEmpty()) return false;
        ItemStack current = inv.getStack(slot);
        ItemStack next;
        if (current.isEmpty()) {
            next = held.copyWithCount(1);
        } else if (ItemStack.canCombine(current, held) && current.getCount() < current.getMaxCount()) {
            next = current.copyWithCount(current.getCount() + 1);
        } else {
            return false;
        }
        inv.setStack(slot, next);
        if (!player.getAbilities().creativeMode) held.decrement(1);
        return true;
    }

    private void handlePressCrank(ServerPlayerEntity player, BlockPos pos) {
        if (!canReach(player, pos)) return;
        long now = System.nanoTime();
        Long last = lastCrank.get(player.getUuid());
        if (last != null && now - last < CRANK_COOLDOWN_NANOS) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof ApplePressBlockEntity be)) return;
        lastCrank.put(player.getUuid(), now);
        for (int i = 0; i < CRANK_BONUS_TICKS; i++) {
            VineryPressStateReader.State state = VineryPressStateReader.read(be);
            if (state.progress1() <= 0 && state.progress2() <= 0) break;
            be.tick(world, pos, world.getBlockState(pos), be);
        }
        world.playSound(null, pos, SoundEvents.BLOCK_WOOD_HIT, SoundCategory.BLOCKS, 0.6f, 0.7f);
        syncAll(be);
    }
}
