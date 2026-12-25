package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.ApplePressAdapter;
import com.seuusuario.handsonvinery.ApplePressZone;
import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public class PressInteractionScreen extends StationScreen {
    private final Direction facing;
    private ApplePressZone hovered;

    public PressInteractionScreen(BlockPos pos, Direction facing) {
        super(Text.translatable("handsonvinery.title.press"), pos);
        this.facing = facing;
    }

    public ApplePressZone hovered() {
        return hovered;
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return ApplePressAdapter.isPress(state);
    }

    @Override
    protected int zoneAt(double x, double y) {
        int best = -1;
        double distance = Double.MAX_VALUE;
        for (ApplePressZone zone : ApplePressZone.values()) {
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
                StationGeometry.box(pos, facing, 0, 0, -0.5, 1, 2.0, 0.5)).isPresent();
    }

    /** Qualquer parte da prensa fora das zonas serve para girar a manivela. */
    @Override
    protected boolean overWorkArea(double x, double y) {
        return overMachine(x, y);
    }

    @Override
    protected Vec3d gestureCenter() {
        return StationGeometry.local(pos, facing, 0.5, 1.5, 0);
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
        int index = zoneAt(mouseX, mouseY);
        hovered = index < 0 ? null : ApplePressZone.values()[index];
        drawHeader(context, "handsonvinery.help.press");
        var snapshot = HandsOnVineryClient.PRESSES.get(pos);
        if (snapshot != null) {
            var state = snapshot.state();
            drawBar(context, 34, Text.translatable("handsonvinery.mashing"), state.progress1(), state.max1(), 0xFFB5651D);
            drawBar(context, 60, Text.translatable("handsonvinery.pressing"), state.progress2(), state.max2(), 0xFFE0A030);
        }
        drawInventory(context, mouseX, mouseY);
        if (snapshot != null && heldStack().isEmpty() && hovered != null) {
            drawZoneTooltip(context, mouseX, mouseY, hovered.key(), snapshot.items().get(hovered.slot));
        }
        drawCursor(context, mouseX, mouseY);
    }
}
