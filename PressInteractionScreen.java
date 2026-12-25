package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.ApplePressAdapter;
import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

public class PressInteractionScreen extends StationScreen {
    PressInteractionScreen(OpenStation station) {
        super(Text.translatable("handsonvinery.title.press"), station);
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return ApplePressAdapter.isPress(state);
    }

    @Override
    protected boolean overMachine(double x, double y) {
        return StationCameraManager.raycast(x, y,
                StationGeometry.box(pos, station.view, 0, 0, -0.5, 1, 1.9, 0.5)).isPresent();
    }

    /** Qualquer parte da prensa serve para girar o manípulo. */
    @Override
    protected boolean overWorkArea(double x, double y) {
        return overMachine(x, y);
    }

    @Override
    protected int outputSlot() {
        return 3;
    }

    @Override
    protected Vec3d gestureCenter() {
        return StationGeometry.local(pos, station.view, 0.5, 1.0, 0);
    }

    @Override
    protected void onTurn(float radians) {
        HandsOnVineryClient.turn(pos, radians);
    }

    @Override
    protected Identifier clickPacket() {
        return HandsOnVineryPackets.PRESS_ZONE_CLICK;
    }

    @Override
    protected Identifier workPacket() {
        return HandsOnVineryPackets.PRESS_CRANK;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        var snapshot = HandsOnVineryClient.PRESSES.get(pos);
        if (snapshot != null) {
            var state = snapshot.state();
            boolean mashing = state.progress1() > 0;
            drawBadge(context, StationGeometry.local(pos, station.view, 1.15, 0.8, 0),
                    mashing ? state.progress1() : state.progress2(), mashing ? state.max1() : state.max2());
        }
        drawScreen(context, mouseX, mouseY);
    }
}
