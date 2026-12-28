package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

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

    /** Lista o que está dissolvido; o vinho pronto é o primeiro a sair. */
    private void drinkTooltip(DrawContext context, List<ItemStack> items, int fluid, int x, int y) {
        List<Text> lines = new ArrayList<>();
        if (!items.get(5).isEmpty()) lines.add(line("handsonvinery.ready", items.get(5)));
        for (int slot = 1; slot <= 3; slot++) {
            if (VineryBarrelAdapter.isBottle(items.get(slot))) lines.add(line("handsonvinery.dissolved", items.get(slot)));
        }
        if (!items.get(4).isEmpty()) lines.add(line("handsonvinery.dissolved", items.get(4)));
        if (lines.isEmpty() && fluid <= 0) return;
        lines.add(0, Text.translatable("handsonvinery.drink"));
        context.drawTooltip(textRenderer, lines, x, y);
    }

    private static Text line(String key, ItemStack stack) {
        return Text.translatable(key).append(" " + stack.getCount() + "× ").append(stack.getName());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        var snapshot = HandsOnVineryClient.BARRELS.get(pos);
        if (snapshot != null) {
            drawBadge(context, StationGeometry.local(pos, station.view, 1.15, 1.08, 0),
                    snapshot.state().time(), snapshot.state().maxTime());
        }
        drawScreen(context, mouseX, mouseY);
        if (snapshot != null && heldStack().isEmpty() && !stirring() && zoneAt(mouseX, mouseY) < 0
                && overDrink(mouseX, mouseY) && !overBook(mouseX, mouseY) && !HandsOnVineryClient.stickHit(station, mouseX, mouseY)) {
            drinkTooltip(context, snapshot.items(), snapshot.state().fluid(), mouseX, mouseY);
        }
    }
}
