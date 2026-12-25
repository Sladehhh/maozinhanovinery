package com.seuusuario.handsonvinery.client;

import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

/** Screen transparente compartilhada pelas estações. */
public abstract class StationScreen extends Screen {
    protected final BlockPos pos;

    protected StationScreen(Text title, BlockPos pos) {
        super(title);
        this.pos = pos;
    }

    protected abstract boolean stillValid(BlockState state);

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void tick() {
        var player = client.player;
        if (player == null || client.world == null || !player.isAlive() || player.hurtTime > 0
                || player.getEyePos().squaredDistanceTo(pos.toCenterPos()) > 36.0
                || !stillValid(client.world.getBlockState(pos))) {
            close();
        }
    }

    @Override
    public void removed() {
        StationCameraManager.close();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        if (amount != 0) selectSlot(Math.floorMod(client.player.getInventory().selectedSlot - (int) Math.signum(amount), 9));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_9) {
            selectSlot(keyCode - GLFW.GLFW_KEY_1);
            return true;
        }
        if (client.options.inventoryKey.matchesKey(keyCode, scanCode)) {
            close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void selectSlot(int slot) {
        client.player.getInventory().selectedSlot = slot;
        client.player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(slot));
    }

    protected void drawHeader(DrawContext context, String helpKey) {
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 10, 0xFFF4E3B2);
        context.drawCenteredTextWithShadow(textRenderer, Text.translatable(helpKey), width / 2, 22, 0xFFBBBBBB);
    }

    protected void drawBar(DrawContext context, int y, Text label, int value, int max, int color) {
        int w = 120, x = 10;
        float f = max <= 0 ? 0 : Math.min(1f, (float) value / max);
        context.drawTextWithShadow(textRenderer, label.copy().append(" " + Math.round(f * 100) + "%"), x, y, 0xFFFFFFFF);
        context.fill(x, y + 11, x + w, y + 17, 0xA0000000);
        context.fill(x + 1, y + 12, x + 1 + Math.round((w - 2) * f), y + 16, color);
    }

    protected void drawZoneTooltip(DrawContext context, int mouseX, int mouseY, String zoneKey, ItemStack stack) {
        Text text = Text.translatable(zoneKey);
        if (stack != null) {
            text = text.copy().append(": ").append(stack.isEmpty()
                    ? Text.translatable("handsonvinery.empty")
                    : Text.literal(stack.getCount() + "× ").append(stack.getName()));
        }
        context.drawTooltip(textRenderer, text, mouseX, mouseY);
    }
}
