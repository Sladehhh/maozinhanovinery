package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemStack;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

public class BarrelInteractionScreen extends StationScreen {
    BarrelInteractionScreen(OpenStation station) {
        super(Text.translatable("handsonvinery.title.barrel"), station);
    }

    @Override
    protected boolean overMachine(double x, double y) {
        return StationCameraManager.raycast(x, y,
                StationGeometry.box(pos, station.view, 0, 0, -0.5, 1, 1.15, 0.5)).isPresent();
    }

    @Override
    protected boolean overWorkArea(double x, double y) {
        return overMachine(x, y);
    }

    @Override
    protected boolean overDrink(double x, double y) {
        return StationCameraManager.raycast(x, y,
                StationGeometry.box(pos, station.view, 0.125, 0.2, -0.43, 0.875, 0.98, 0.43)).isPresent();
    }

    @Override
    protected int outputSlot() {
        return 5;
    }

    @Override
    protected Vec3d gestureCenter() {
        return StationGeometry.local(pos, station.view, 0.5, 0.9, 0);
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
        var snapshot = HandsOnVineryClient.BARRELS.get(pos);
        if (snapshot != null) {
            drawBadge(context, StationGeometry.local(pos, station.view, 1.15, 1.08, 0),
                    snapshot.state().time(), snapshot.state().maxTime());
        }
        drawScreen(context, mouseX, mouseY);
        if (snapshot != null && heldStack().isEmpty() && zoneAt(mouseX, mouseY) < 0 && overDrink(mouseX, mouseY)) {
            MutableText text = Text.translatable("handsonvinery.drink");
            for (int slot = 1; slot <= 3; slot++) {
                ItemStack stack = snapshot.items().get(slot);
                if (VineryBarrelAdapter.isBottle(stack)) {
                    text = text.append(" · " + stack.getCount() + "× ").append(stack.getName());
                }
            }
            if (snapshot.state().fluid() > 0 || !text.getSiblings().isEmpty()) {
                context.drawTooltip(textRenderer, text, mouseX, mouseY);
            }
        }
    }
}
