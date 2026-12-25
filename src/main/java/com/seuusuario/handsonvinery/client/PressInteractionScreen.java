package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.ApplePressAdapter;
import com.seuusuario.handsonvinery.ApplePressZone;
import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.StationGeometry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;

public class PressInteractionScreen extends StationScreen {
    private static final double STEP = Math.PI / 2;
    private static final long COOLDOWN_NANOS = 100_000_000L;

    private final Direction facing;
    private ApplePressZone hovered;
    private boolean dragging;
    private double lastAngle;
    private double accumulated;
    private long lastSent;

    public PressInteractionScreen(BlockPos pos, Direction facing) {
        super(Text.translatable("handsonvinery.title.press"), pos);
        this.facing = facing;
    }

    public BlockPos pos() {
        return pos;
    }

    public ApplePressZone hovered() {
        return hovered;
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return ApplePressAdapter.isPress(state);
    }

    private ApplePressZone pick(double mouseX, double mouseY) {
        ApplePressZone best = null;
        double distance = Double.MAX_VALUE;
        for (ApplePressZone zone : ApplePressZone.values()) {
            var hit = StationCameraManager.raycast(mouseX, mouseY, zone.box(pos, facing));
            if (hit.isPresent() && hit.get() < distance) {
                distance = hit.get();
                best = zone;
            }
        }
        return best;
    }

    private Double mouseAngle(double mouseX, double mouseY) {
        double[] axis = StationCameraManager.projectToScreen(
                StationGeometry.local(pos, facing, 0.5, HandsOnVineryClient.CRANK_HEIGHT, 0));
        return axis == null ? null : Math.atan2(mouseY - axis[1], mouseX - axis[0]);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        hovered = dragging ? ApplePressZone.CRANK : pick(mouseX, mouseY);
        drawHeader(context, "handsonvinery.help.press");
        var snapshot = HandsOnVineryClient.PRESSES.get(pos);
        if (snapshot == null) return;
        var state = snapshot.state();
        drawBar(context, 40, Text.translatable("handsonvinery.mashing"), state.progress1(), state.max1(), 0xFFB5651D);
        drawBar(context, 62, Text.translatable("handsonvinery.pressing"), state.progress2(), state.max2(), 0xFFE0A030);
        if (hovered == ApplePressZone.CRANK) {
            context.drawCenteredTextWithShadow(textRenderer, Text.translatable("handsonvinery.help.crank"),
                    width / 2, 34, 0xFFFFE080);
            drawZoneTooltip(context, mouseX, mouseY, hovered.key(), null);
        } else if (hovered != null) {
            drawZoneTooltip(context, mouseX, mouseY, hovered.key(), snapshot.items().get(hovered.slot));
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        ApplePressZone zone = pick(mouseX, mouseY);
        if (zone == null || button > 1) return false;
        if (zone == ApplePressZone.CRANK) {
            Double angle = mouseAngle(mouseX, mouseY);
            if (button == 0 && angle != null) {
                dragging = true;
                lastAngle = angle;
                accumulated = 0;
            }
            return true;
        }
        var buf = PacketByteBufs.create();
        buf.writeBlockPos(pos);
        buf.writeVarInt(zone.ordinal());
        buf.writeBoolean(button == 0);
        ClientPlayNetworking.send(HandsOnVineryPackets.PRESS_ZONE_CLICK, buf);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (!dragging || button != 0) return false;
        Double angle = mouseAngle(mouseX, mouseY);
        if (angle == null) return true;
        double change = MathHelper.wrapDegrees(Math.toDegrees(angle - lastAngle));
        change = Math.toRadians(change);
        lastAngle = angle;
        // ângulo de tela cresce no sentido horário; rotação em +Y é anti-horária vista de cima
        HandsOnVineryClient.turnCrank(pos, (float) -change);
        accumulated = MathHelper.clamp(accumulated + change, -STEP, STEP);
        long now = System.nanoTime();
        if (Math.abs(accumulated) >= STEP - 1.0e-6 && now - lastSent >= COOLDOWN_NANOS) {
            lastSent = now;
            accumulated = 0;
            var buf = PacketByteBufs.create();
            buf.writeBlockPos(pos);
            ClientPlayNetworking.send(HandsOnVineryPackets.PRESS_CRANK, buf);
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) dragging = false;
        return true;
    }
}
