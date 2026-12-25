package com.seuusuario.handsonvinery.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/** Tela transparente: inventário para arrastar itens e gesto circular (mexer / girar). */
public abstract class StationScreen extends Screen {
    private static final double STEP = Math.PI / 2;
    private static final long COOLDOWN_NANOS = 100_000_000L;
    private static final int SLOT = 18;

    protected final BlockPos pos;
    /** Slot do inventário preso ao cursor, ou -1. */
    private int held = -1;
    private boolean gesture;
    private boolean moved;
    private double lastAngle;
    private double accumulated;
    private long lastSent;

    protected StationScreen(Text title, BlockPos pos) {
        super(title);
        this.pos = pos;
    }

    public BlockPos pos() {
        return pos;
    }

    protected abstract boolean stillValid(BlockState state);
    /** Zona sob o cursor, ou -1. */
    protected abstract int zoneAt(double x, double y);
    protected abstract boolean overMachine(double x, double y);
    /** Área onde se pode mexer / girar. */
    protected abstract boolean overWorkArea(double x, double y);
    protected abstract Vec3d gestureCenter();
    protected abstract void onTurn(float radians);
    protected abstract Identifier clickPacket();
    protected abstract Identifier workPacket();

    /** Item que está sendo arrastado, ou vazio. */
    public ItemStack heldStack() {
        if (held < 0 || client == null || client.player == null) return ItemStack.EMPTY;
        return client.player.getInventory().getStack(held);
    }

    private void send(int zone, boolean insert, int invSlot, boolean all) {
        var buf = PacketByteBufs.create();
        buf.writeBlockPos(pos);
        buf.writeVarInt(zone);
        buf.writeBoolean(insert);
        buf.writeVarInt(invSlot);
        buf.writeBoolean(all);
        ClientPlayNetworking.send(clickPacket(), buf);
    }

    private int panelX() {
        return width / 2 - 9 * SLOT / 2;
    }

    private int panelY() {
        return height - 4 * SLOT - 8;
    }

    private boolean overPanel(double x, double y) {
        return x >= panelX() - 4 && x < panelX() + 9 * SLOT + 4 && y >= panelY() - 4;
    }

    /** Índice do inventário (0-8 hotbar, 9-35 mochila) sob o cursor, ou -1. */
    private int slotAt(double x, double y) {
        int col = MathHelper.floor((x - panelX()) / SLOT);
        if (col < 0 || col > 8) return -1;
        double dy = y - panelY();
        if (dy >= 0 && dy < 3 * SLOT) return 9 + (int) (dy / SLOT) * 9 + col;
        if (dy >= 3 * SLOT + 4 && dy < 4 * SLOT + 4) return col;
        return -1;
    }

    protected void drawInventory(DrawContext context, int mouseX, int mouseY) {
        var inventory = client.player.getInventory();
        context.fill(panelX() - 4, panelY() - 4, panelX() + 9 * SLOT + 4, height - 1, 0xC02A1A10);
        for (int i = 0; i < 36; i++) {
            int x = panelX() + (i % 9) * SLOT;
            int y = panelY() + (i < 9 ? 3 * SLOT + 4 : (i / 9 - 1) * SLOT);
            boolean hover = slotAt(mouseX, mouseY) == i;
            context.fill(x, y, x + 17, y + 17, i == held ? 0xFF7A5C2E : hover ? 0xFF6B4A33 : 0xFF4A3022);
            if (i == inventory.selectedSlot) context.fill(x, y + 16, x + 17, y + 17, 0xFFFFE080);
            ItemStack stack = inventory.getStack(i);
            context.drawItem(stack, x, y);
            context.drawItemInSlot(textRenderer, stack, x, y);
        }
    }

    /** Chamar por último no render: tooltip do inventário e item preso ao cursor. */
    protected void drawCursor(DrawContext context, int mouseX, int mouseY) {
        ItemStack dragged = heldStack();
        if (!dragged.isEmpty()) {
            context.getMatrices().push();
            context.getMatrices().translate(0, 0, 300);
            context.drawItem(dragged, mouseX - 8, mouseY - 8);
            context.drawItemInSlot(textRenderer, dragged, mouseX - 8, mouseY - 8);
            context.getMatrices().pop();
            return;
        }
        int slot = slotAt(mouseX, mouseY);
        if (slot >= 0 && !client.player.getInventory().getStack(slot).isEmpty()) {
            context.drawItemTooltip(textRenderer, client.player.getInventory().getStack(slot), mouseX, mouseY);
        }
    }

    private Double mouseAngle(double x, double y) {
        double[] axis = StationCameraManager.projectToScreen(gestureCenter());
        return axis == null ? null : Math.atan2(y - axis[1], x - axis[0]);
    }

    /** Solta o item arrastado sobre a máquina. */
    private void drop(double x, double y, boolean all) {
        int zone = zoneAt(x, y);
        if (zone >= 0 || overMachine(x, y)) send(zone, true, held, all);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button > 1) return false;
        if (overPanel(x, y)) {
            int slot = slotAt(x, y);
            held = -1;
            if (slot >= 0 && !client.player.getInventory().getStack(slot).isEmpty()) {
                if (hasShiftDown()) send(-1, true, slot, true);
                else held = slot;
            }
            return true;
        }
        if (held >= 0) { // modo clicar-e-clicar; direito coloca 1 e continua segurando
            drop(x, y, button == 0 && hasShiftDown());
            if (button == 0) held = -1;
            return true;
        }
        int zone = zoneAt(x, y);
        if (zone >= 0) {
            send(zone, button == 0, client.player.getInventory().selectedSlot, hasShiftDown());
            return true;
        }
        if (!overWorkArea(x, y)) return false;
        if (button == 1) {
            send(-1, false, client.player.getInventory().selectedSlot, hasShiftDown());
            return true;
        }
        Double angle = mouseAngle(x, y);
        if (angle != null) {
            gesture = true;
            moved = false;
            lastAngle = angle;
            accumulated = 0;
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double deltaX, double deltaY) {
        if (!gesture || button != 0) return held >= 0;
        Double angle = mouseAngle(x, y);
        if (angle == null) return true;
        double change = Math.toRadians(MathHelper.wrapDegrees(Math.toDegrees(angle - lastAngle)));
        lastAngle = angle;
        if (Math.abs(change) > 0.03) moved = true;
        onTurn((float) -change);
        accumulated = MathHelper.clamp(accumulated + change, -STEP, STEP);
        long now = System.nanoTime();
        if (Math.abs(accumulated) >= STEP - 1.0e-6 && now - lastSent >= COOLDOWN_NANOS) {
            lastSent = now;
            accumulated = 0;
            var buf = PacketByteBufs.create();
            buf.writeBlockPos(pos);
            ClientPlayNetworking.send(workPacket(), buf);
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button != 0) return true;
        if (gesture) {
            gesture = false;
            // clique sem girar = colocar o item da mão
            if (!moved) send(-1, true, client.player.getInventory().selectedSlot, hasShiftDown());
        } else if (held >= 0 && !overPanel(x, y)) {
            drop(x, y, hasShiftDown());
            held = -1;
        }
        return true;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void tick() {
        var player = client.player;
        if (held >= 0 && heldStack().isEmpty()) held = -1;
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
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 8, 0xFFF4E3B2);
        context.drawCenteredTextWithShadow(textRenderer, Text.translatable(helpKey), width / 2, 20, 0xFFBBBBBB);
    }

    protected void drawBar(DrawContext context, int y, Text label, int value, int max, int color) {
        int w = 90, x = 8;
        float f = max <= 0 ? 0 : Math.min(1f, (float) value / max);
        context.fill(x - 3, y - 3, x + w + 3, y + 19, 0xA02A1A10);
        context.drawTextWithShadow(textRenderer, label.copy().append(" " + Math.round(f * 100) + "%"), x, y, 0xFFF4E3B2);
        context.fill(x, y + 11, x + w, y + 16, 0xC0000000);
        context.fill(x + 1, y + 12, x + 1 + Math.round((w - 2) * f), y + 15, color);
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
