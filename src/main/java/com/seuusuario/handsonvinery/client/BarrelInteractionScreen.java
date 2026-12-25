package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.BarrelZone;
import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.block.BlockState;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

public class BarrelInteractionScreen extends StationScreen {
    private final Direction facing;
    private BarrelZone hovered;

    public BarrelInteractionScreen(BlockPos pos, Direction facing) {
        super(Text.translatable("handsonvinery.title.barrel"), pos);
        this.facing = facing;
    }

    public BlockPos pos() {
        return pos;
    }

    public BarrelZone hovered() {
        return hovered;
    }

    @Override
    protected boolean stillValid(BlockState state) {
        return VineryBarrelAdapter.isBarrel(state) && state.get(HorizontalFacingBlock.FACING) == facing;
    }

    private BarrelZone pick(double mouseX, double mouseY) {
        BarrelZone best = null;
        double distance = Double.MAX_VALUE;
        for (BarrelZone zone : BarrelZone.values()) {
            var hit = StationCameraManager.raycast(mouseX, mouseY, zone.box(pos, facing));
            if (hit.isPresent() && hit.get() < distance) {
                distance = hit.get();
                best = zone;
            }
        }
        return best;
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        hovered = pick(mouseX, mouseY);
        drawHeader(context, "handsonvinery.help.barrel");
        var snapshot = HandsOnVineryClient.BARRELS.get(pos);
        if (snapshot == null) return;
        var state = snapshot.state();
        Text juice = Text.translatable("handsonvinery.fluid");
        if (!state.juice().isEmpty()) juice = juice.copy().append(" (" + state.juice().replace('_', ' ') + ")");
        drawBar(context, 40, juice, state.fluid(), state.maxFluid(), 0xFF9B2D5C);
        drawBar(context, 62, Text.translatable("handsonvinery.ferment"), state.time(), state.maxTime(), 0xFFE0A030);
        if (hovered != null) drawZoneTooltip(context, mouseX, mouseY, hovered.key(), snapshot.items().get(hovered.slot));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        BarrelZone zone = pick(mouseX, mouseY);
        if (zone == null || button > 1) return false;
        var buf = PacketByteBufs.create();
        buf.writeBlockPos(pos);
        buf.writeVarInt(zone.ordinal());
        buf.writeBoolean(button == 0);
        ClientPlayNetworking.send(HandsOnVineryPackets.ZONE_CLICK, buf);
        return true;
    }
}
