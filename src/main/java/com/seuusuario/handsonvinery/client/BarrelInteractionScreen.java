package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.BarrelZone;
import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.block.BlockState;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public class BarrelInteractionScreen extends StationScreen {
    private final Direction facing;
    private final boolean open;
    private final double top;
    private BarrelZone hovered;

    public BarrelInteractionScreen(BlockPos pos, Direction facing, boolean open, double top) {
        super(Text.translatable("handsonvinery.title.barrel"), pos);
        this.facing = facing;
        this.open = open;
        this.top = top;
    }

    public boolean open() {
        return open;
    }

    public double top() {
        return top;
    }

    public BarrelZone hovered() {
        return hovered;
    }

    /** Com o barril aberto, os ingredientes ficam dentro do líquido, sem zonas na frente. */
    public boolean visible(BarrelZone zone) {
        return !open || (zone != BarrelZone.INGREDIENT_1 && zone != BarrelZone.INGREDIENT_2
                && zone != BarrelZone.INGREDIENT_3);
    }

    private Box liquid() {
        return StationGeometry.box(pos, facing, 0.14, top - 0.05, -0.36, 0.86, top + 0.15, 0.36);
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return VineryBarrelAdapter.isBarrel(state) && state.get(HorizontalFacingBlock.FACING) == facing;
    }

    @Override
    protected int zoneAt(double x, double y) {
        int best = -1;
        double distance = Double.MAX_VALUE;
        for (BarrelZone zone : BarrelZone.values()) {
            if (!visible(zone)) continue;
            var hit = StationCameraManager.raycast(x, y, zone.box(pos, facing));
            if (hit.isPresent() && hit.get() < distance) {
                distance = hit.get();
                best = zone.ordinal();
            }
        }
        return best;
    }

    @Override
    protected boolean overMachine(double x, double y) {
        return StationCameraManager.raycast(x, y,
                StationGeometry.box(pos, facing, 0, 0, -0.5, 1, top + 0.15, 0.5)).isPresent();
    }

    @Override
    protected boolean overWorkArea(double x, double y) {
        return open && StationCameraManager.raycast(x, y, liquid()).isPresent();
    }

    @Override
    protected Vec3d gestureCenter() {
        return StationGeometry.local(pos, facing, 0.5, top, 0);
    }

    @Override
    protected void onTurn(float radians) {
        HandsOnVineryClient.turn(pos, radians);
    }

    @Override
    protected Identifier clickPacket() {
        return HandsOnVineryPackets.ZONE_CLICK;
    }

    @Override
    protected Identifier workPacket() {
        return HandsOnVineryPackets.STIR;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        int index = zoneAt(mouseX, mouseY);
        hovered = index < 0 ? null : BarrelZone.values()[index];
        drawHeader(context, open ? "handsonvinery.help.barrel" : "handsonvinery.help.blocked");
        var snapshot = HandsOnVineryClient.BARRELS.get(pos);
        if (snapshot != null) {
            var state = snapshot.state();
            drawBar(context, 34, Text.translatable("handsonvinery.fluid"), state.fluid(), state.maxFluid(), 0xFFB03A6A);
            drawBar(context, 60, Text.translatable("handsonvinery.ferment"), state.time(), state.maxTime(), 0xFFE0A030);
        }
        drawInventory(context, mouseX, mouseY);
        if (snapshot != null && heldStack().isEmpty()) {
            if (hovered != null) {
                drawZoneTooltip(context, mouseX, mouseY, hovered.key(), snapshot.items().get(hovered.slot));
            } else if (overWorkArea(mouseX, mouseY)) {
                Text text = Text.translatable("handsonvinery.zone.liquid");
                for (int slot = 1; slot <= 3; slot++) {
                    ItemStack stack = snapshot.items().get(slot);
                    if (!stack.isEmpty()) {
                        text = text.copy().append(" · " + stack.getCount() + "× ").append(stack.getName());
                    }
                }
                context.drawTooltip(textRenderer, text, mouseX, mouseY);
            }
        }
        drawCursor(context, mouseX, mouseY);
    }
}
