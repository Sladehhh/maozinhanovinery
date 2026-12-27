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
import net.minecraft.block.entity.BlockEntityTicker;
import net.minecraft.block.entity.BlockEntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.satisfy.vinery.platform.PlatformHelper;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.satisfy.vinery.core.block.entity.ApplePressBlockEntity;
import net.satisfy.vinery.core.block.entity.FermentationBarrelBlockEntity;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class HandsOnVineryMod implements ModInitializer {
    public static final String MOD_ID = "handsonvinery";
    private static final int CRANK_BONUS_TICKS = 12;
    private static final int STIR_BONUS_TICKS = 6;
    private static final long CRANK_COOLDOWN_NANOS = 95_000_000L;
    private static final double REACH_SQUARED = 36.0;

    /** Definido pelo cliente para abrir a estação sem referenciar classes client-only aqui. */
    public static Consumer<BlockPos> clientOpener = pos -> {};
    /** Definido pelo cliente: a opção "mod ligado" do jogador. */
    public static BooleanSupplier clientEnabled = () -> true;

    /** Jogadores que desligaram o mod. */
    private final Set<UUID> disabled = new HashSet<>();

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
            // mod desligado nas opções: abre o menu normal do Vinery
            if (world.isClient ? !clientEnabled.getAsBoolean() : disabled.contains(player.getUuid())) {
                return ActionResult.PASS;
            }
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
            disabled.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(this::tick);

        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.PREFERENCE, (server, player, handler, buf, sender) -> {
            boolean enabled = buf.readBoolean();
            server.execute(() -> {
                if (enabled) disabled.remove(player.getUuid());
                else disabled.add(player.getUuid());
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.ZONE_CLICK, (server, player, handler, buf, sender) -> {
            Click click = Click.read(buf);
            server.execute(() -> handleBarrelClick(player, click));
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.PRESS_ZONE_CLICK, (server, player, handler, buf, sender) -> {
            Click click = Click.read(buf);
            server.execute(() -> handlePressClick(player, click));
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.PRESS_CRANK, (server, player, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            server.execute(() -> handlePressCrank(player, pos));
        });
        ServerPlayNetworking.registerGlobalReceiver(HandsOnVineryPackets.STIR, (server, player, handler, buf, sender) -> {
            BlockPos pos = buf.readBlockPos();
            server.execute(() -> handleStir(player, pos));
        });
    }

    /** zone = -1: o servidor escolhe o lugar certo para o item. */
    private record Click(BlockPos pos, int zone, boolean insert, int invSlot, boolean all) {
        static Click read(PacketByteBuf buf) {
            return new Click(buf.readBlockPos(), buf.readVarInt(), buf.readBoolean(), buf.readVarInt(), buf.readBoolean());
        }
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

    private void handleBarrelClick(ServerPlayerEntity player, Click click) {
        BlockPos pos = click.pos();
        if (click.zone() < -1 || click.zone() >= BarrelZone.values().length || !canReach(player, pos)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof FermentationBarrelBlockEntity be)) return;
        Inventory inv = (Inventory) be;
        BarrelZone zone = click.zone() < 0 ? null : BarrelZone.values()[click.zone()];

        if (!click.insert() || zone == BarrelZone.OUTPUT_WINE) {
            if (zone == null) { // clique na bebida: tudo o que se dissolveu sai por aqui
                if (!inv.getStack(BarrelZone.OUTPUT_WINE.slot).isEmpty()) zone = BarrelZone.OUTPUT_WINE;
                for (int slot = 3; slot >= 1 && zone == null; slot--) {
                    if (VineryBarrelAdapter.isBottle(inv.getStack(slot))) zone = BarrelZone.values()[slot];
                }
                if (zone == null && be.getFluidLevel() > 0
                        && be.getFluidLevel() >= PlatformHelper.getMaxFluidIncrease()) {
                    finish(be, takeJuice(player, be, inv, click.all()), SoundEvents.ITEM_BOTTLE_FILL);
                    return;
                }
                if (zone == null && !inv.getStack(BarrelZone.WINE_BOTTLE.slot).isEmpty()) {
                    zone = BarrelZone.WINE_BOTTLE;
                }
                for (int slot = 3; slot >= 1 && zone == null; slot--) {
                    if (!inv.getStack(slot).isEmpty()) zone = BarrelZone.values()[slot];
                }
                if (zone == null) return;
            }
            finish(be, extract(player, inv, zone.slot, click.all()), SoundEvents.ENTITY_ITEM_PICKUP);
            return;
        }

        if (click.invSlot() < 0 || click.invSlot() >= 36) return;
        ItemStack source = player.getInventory().getStack(click.invSlot());
        if (source.isEmpty()) return;
        VineryBarrelStateReader.State state = VineryBarrelStateReader.read(be);
        if (zone == null) zone = routeBarrel(world, inv, source, state);
        if (zone == null) return;

        ItemStack shown = source.copyWithCount(1);
        int limit = click.all() ? source.getCount() : 1;
        int moved = 0;
        while (moved < limit && VineryBarrelAdapter.canInsert(world, inv, zone, shown, state)
                && moveOne(player, source, inv, zone.slot)) {
            moved++;
        }
        if (moved > 0) fly(be, true, zone.ordinal(), shown);
        finish(be, moved > 0, SoundEvents.ITEM_BOTTLE_EMPTY);
    }

    /**
     * Desfaz a dissolução: cada garrafa vazia volta a ser uma garrafa de suco.
     * Usa primeiro a garrafa que o barril guardou, depois as do inventário.
     */
    private boolean takeJuice(ServerPlayerEntity player, FermentationBarrelBlockEntity be, Inventory inv,
                              boolean all) {
        int amount = PlatformHelper.getMaxFluidIncrease();
        ItemStack juice = VineryBarrelAdapter.juiceFor(be.getJuiceType());
        if (amount <= 0 || juice.isEmpty() || be.getFluidLevel() < amount) {
            player.sendMessage(Text.translatable("handsonvinery.no_juice"), true);
            return false;
        }
        boolean taken = false;
        do {
            ItemStack empty = inv.getStack(VineryBarrelAdapter.SLOT_BOTTLE);
            if (!VineryBarrelAdapter.isWineBottle(empty)) {
                empty = ItemStack.EMPTY;
                for (int i = 0; i < player.getInventory().size() && empty.isEmpty(); i++) {
                    ItemStack candidate = player.getInventory().getStack(i);
                    if (VineryBarrelAdapter.isWineBottle(candidate)) empty = candidate;
                }
            }
            if (empty.isEmpty() && !player.getAbilities().creativeMode) {
                if (!taken) player.sendMessage(Text.translatable("handsonvinery.need_bottle"), true);
                break;
            }
            if (!empty.isEmpty() && !player.getAbilities().creativeMode) empty.decrement(1);
            be.setFluidLevel(be.getFluidLevel() - amount);
            player.getInventory().offerOrDrop(juice.copy());
            taken = true;
        } while (all && be.getFluidLevel() >= amount);
        return taken;
    }

    /** Prefere completar uma pilha igual; senão usa o primeiro espaço vazio. */
    private static BarrelZone routeBarrel(ServerWorld world, Inventory inv, ItemStack stack,
                                          VineryBarrelStateReader.State state) {
        for (boolean empty : new boolean[]{false, true}) {
            for (BarrelZone zone : BarrelZone.values()) {
                if (zone == BarrelZone.OUTPUT_WINE) continue;
                ItemStack current = inv.getStack(zone.slot);
                boolean fits = empty ? current.isEmpty()
                        : ItemStack.canCombine(current, stack) && current.getCount() < current.getMaxCount();
                if (fits && VineryBarrelAdapter.canInsert(world, inv, zone, stack, state)) return zone;
            }
        }
        return null;
    }

    private void handlePressClick(ServerPlayerEntity player, Click click) {
        BlockPos pos = click.pos();
        if (click.zone() < -1 || click.zone() >= ApplePressZone.values().length || !canReach(player, pos)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof ApplePressBlockEntity be)) return;
        Inventory inv = (Inventory) be;
        ApplePressZone zone = click.zone() < 0 ? null : ApplePressZone.values()[click.zone()];

        if (!click.insert() || zone == ApplePressZone.OUTPUT) {
            if (zone != null) finish(be, extract(player, inv, zone.slot, click.all()), SoundEvents.ENTITY_ITEM_PICKUP);
            return;
        }

        if (click.invSlot() < 0 || click.invSlot() >= 36) return;
        ItemStack source = player.getInventory().getStack(click.invSlot());
        if (source.isEmpty()) return;
        if (zone == null) {
            for (ApplePressZone candidate : ApplePressZone.values()) {
                if (ApplePressAdapter.canInsert(world, candidate, source)) {
                    zone = candidate;
                    break;
                }
            }
        }
        if (zone == null || !ApplePressAdapter.canInsert(world, zone, source)) return;

        ItemStack shown = source.copyWithCount(1);
        int limit = click.all() ? source.getCount() : 1;
        int moved = 0;
        while (moved < limit && moveOne(player, source, inv, zone.slot)) moved++;
        if (moved > 0) fly(be, false, zone.ordinal(), shown);
        finish(be, moved > 0, SoundEvents.ENTITY_ITEM_FRAME_ADD_ITEM);
    }

    private static void fly(BlockEntity be, boolean barrel, int zone, ItemStack stack) {
        for (ServerPlayerEntity player : PlayerLookup.tracking(be)) {
            HandsOnVineryPackets.sendFly(player, be.getPos(), barrel, zone, stack);
        }
    }

    private static void finish(BlockEntity be, boolean changed, SoundEvent sound) {
        if (changed) {
            be.markDirty();
            be.getWorld().playSound(null, be.getPos(), sound, SoundCategory.BLOCKS, 0.7f, 1.0f);
        }
        // reenvia mesmo sem mudança para corrigir qualquer estado antigo no cliente
        syncAll(be);
    }

    private static boolean extract(PlayerEntity player, Inventory inv, int slot, boolean all) {
        if (inv.getStack(slot).isEmpty()) return false;
        ItemStack removed = all ? inv.removeStack(slot) : inv.removeStack(slot, 1);
        player.getInventory().offerOrDrop(removed);
        return true;
    }

    private static boolean moveOne(PlayerEntity player, ItemStack source, Inventory inv, int slot) {
        if (source.isEmpty()) return false;
        ItemStack current = inv.getStack(slot);
        ItemStack next;
        if (current.isEmpty()) {
            next = source.copyWithCount(1);
        } else if (ItemStack.canCombine(current, source) && current.getCount() < current.getMaxCount()) {
            next = current.copyWithCount(current.getCount() + 1);
        } else {
            return false;
        }
        inv.setStack(slot, next);
        if (!player.getAbilities().creativeMode) source.decrement(1);
        return true;
    }

    private boolean cooldown(ServerPlayerEntity player) {
        long now = System.nanoTime();
        Long last = lastCrank.get(player.getUuid());
        if (last != null && now - last < CRANK_COOLDOWN_NANOS) return true;
        lastCrank.put(player.getUuid(), now);
        return false;
    }

    /** Executa um tick extra usando o ticker do próprio bloco. */
    @SuppressWarnings("unchecked")
    private static <T extends BlockEntity> void extraTick(ServerWorld world, T be) {
        BlockState state = world.getBlockState(be.getPos());
        BlockEntityTicker<T> ticker = state.getBlockEntityTicker(world, (BlockEntityType<T>) be.getType());
        if (ticker != null) ticker.tick(world, be.getPos(), state, be);
    }

    private void handlePressCrank(ServerPlayerEntity player, BlockPos pos) {
        if (!canReach(player, pos) || cooldown(player)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof ApplePressBlockEntity be)) return;
        for (int i = 0; i < CRANK_BONUS_TICKS; i++) {
            VineryPressStateReader.State state = VineryPressStateReader.read(be);
            if (state.progress1() <= 0 && state.progress2() <= 0) break;
            extraTick(world, be);
        }
        world.playSound(null, pos, SoundEvents.BLOCK_WOOD_HIT, SoundCategory.BLOCKS, 0.6f, 0.7f);
        world.playSound(null, pos, SoundEvents.BLOCK_HONEY_BLOCK_BREAK, SoundCategory.BLOCKS, 0.4f, 1.1f);
        syncAll(be);
    }

    private void handleStir(ServerPlayerEntity player, BlockPos pos) {
        if (!canReach(player, pos) || cooldown(player)) return;
        ServerWorld world = player.getServerWorld();
        if (!(world.getBlockEntity(pos) instanceof FermentationBarrelBlockEntity be)) return;
        for (int i = 0; i < STIR_BONUS_TICKS; i++) {
            if (VineryBarrelStateReader.read(be).time() <= 0) break;
            extraTick(world, be);
        }
        world.playSound(null, pos, SoundEvents.ENTITY_GENERIC_SPLASH, SoundCategory.BLOCKS, 0.15f, 1.4f);
        syncAll(be);
    }
}
