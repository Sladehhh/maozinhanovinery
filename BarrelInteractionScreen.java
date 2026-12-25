package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

public class BarrelInteractionScreen extends StationScreen {
    BarrelInteractionScreen(OpenStation station) {
        super(Text.translatable("handsonvinery.title.barrel"), station);
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return VineryBarrelAdapter.isBarrel(state);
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
            drawBadge(context, StationGeometry.local(pos, station.view, 1.08, 1.0, 0),
                    snapshot.state().time(), snapshot.state().maxTime());
        }
        drawScreen(context, mouseX, mouseY);
    }
}
