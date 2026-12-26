package com.seuusuario.handsonvinery;

import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

public final class HandsOnVineryPackets {
    public static final Identifier SYNC_BARREL = id("sync_barrel");
    public static final Identifier SYNC_PRESS = id("sync_press");
    public static final Identifier ZONE_CLICK = id("zone_click");
    public static final Identifier PRESS_ZONE_CLICK = id("press_zone_click");
    public static final Identifier PRESS_CRANK = id("press_crank");
    public static final Identifier STIR = id("stir");
    public static final Identifier FLY = id("fly");
    public static final Identifier PREFERENCE = id("preference");

    public record BarrelSnapshot(BlockPos pos, List<ItemStack> items, VineryBarrelStateReader.State state) {
        public static BarrelSnapshot read(PacketByteBuf buf) {
            return new BarrelSnapshot(buf.readBlockPos(), readItems(buf, 6), new VineryBarrelStateReader.State(
                    buf.readVarInt(), buf.readVarInt(), buf.readString(), buf.readVarInt(), buf.readVarInt()));
        }
    }

    public record PressSnapshot(BlockPos pos, List<ItemStack> items, VineryPressStateReader.State state) {
        public static PressSnapshot read(PacketByteBuf buf) {
            return new PressSnapshot(buf.readBlockPos(), readItems(buf, 4), new VineryPressStateReader.State(
                    buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
        }
    }

    private HandsOnVineryPackets() {}

    private static Identifier id(String path) {
        return new Identifier(HandsOnVineryMod.MOD_ID, path);
    }

    private static List<ItemStack> readItems(PacketByteBuf buf, int count) {
        List<ItemStack> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) items.add(buf.readItemStack());
        return items;
    }

    /** Cria um buffer novo para cada jogador. */
    public static void sendBarrel(ServerPlayerEntity player, BlockEntity be) {
        PacketByteBuf buf = PacketByteBufs.create();
        buf.writeBlockPos(be.getPos());
        for (int i = 0; i < 6; i++) buf.writeItemStack(((Inventory) be).getStack(i));
        VineryBarrelStateReader.State s = VineryBarrelStateReader.read(be);
        buf.writeVarInt(s.fluid());
        buf.writeVarInt(s.maxFluid());
        buf.writeString(s.juice());
        buf.writeVarInt(s.time());
        buf.writeVarInt(s.maxTime());
        ServerPlayNetworking.send(player, SYNC_BARREL, buf);
    }

    /** Animação do item voando para dentro da estação. */
    public static void sendFly(ServerPlayerEntity player, BlockPos pos, boolean barrel, int zone, ItemStack stack) {
        PacketByteBuf buf = PacketByteBufs.create();
        buf.writeBlockPos(pos);
        buf.writeBoolean(barrel);
        buf.writeVarInt(zone);
        buf.writeItemStack(stack);
        ServerPlayNetworking.send(player, FLY, buf);
    }

    public static void sendPress(ServerPlayerEntity player, BlockEntity be) {
        PacketByteBuf buf = PacketByteBufs.create();
        buf.writeBlockPos(be.getPos());
        for (int i = 0; i < 4; i++) buf.writeItemStack(((Inventory) be).getStack(i));
        VineryPressStateReader.State s = VineryPressStateReader.read(be);
        buf.writeVarInt(s.progress1());
        buf.writeVarInt(s.max1());
        buf.writeVarInt(s.progress2());
        buf.writeVarInt(s.max2());
        ServerPlayNetworking.send(player, SYNC_PRESS, buf);
    }
}
