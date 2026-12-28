package com.seuusuario.handsonvinery.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/** Tela sem menus: inventário para arrastar itens, graveto livre (barril) e giro (prensa). */
public abstract class StationScreen extends Screen {
    private static final double STEP = Math.PI / 2;
    private static final long COOLDOWN_NANOS = 100_000_000L;
    private static final int SLOT = 18;

    protected final OpenStation station;
    protected final BlockPos pos;
    /** Slot do inventário preso ao cursor, ou -1. */
    private int held = -1;
    private boolean gesture;
    private boolean moved;
    private double lastAngle;
    private double accumulated;
    private long lastSent;
    private final RecipeBook book;
    private double pressX, pressY;
    /** Distância entre o graveto e o ponto em que foi agarrado. */
    private double gripX, gripZ;

    protected StationScreen(Text title, OpenStation station) {
        super(title);
        this.station = station;
        this.pos = station.pos;
        this.book = new RecipeBook(station, slot -> send(-1, true, slot, false));
    }

    /** Item sob o cursor, ou null. */
    private HandsOnVineryClient.Target pick(double x, double y) {
        if (book.contains(x, y)) return null;
        HandsOnVineryClient.Target best = null;
        double distance = Double.MAX_VALUE;
        for (var target : HandsOnVineryClient.targets(station)) {
            var hit = StationCameraManager.raycast(x, y, new Box(target.at(), target.at()).expand(0.09));
            if (hit.isPresent() && hit.get() < distance) {
                distance = hit.get();
                best = target;
            }
        }
        return best;
    }

    /** Slot do item sob o cursor, ou -1. */
    protected int zoneAt(double x, double y) {
        var target = pick(x, y);
        return target == null ? -1 : target.slot();
    }

    protected boolean stirring() {
        return (gesture && moved) || HandsOnVineryClient.turning(pos);
    }

    /** Destaca o item ou o graveto sob o mouse. */
    private void hover(double x, double y) {
        boolean free = heldStack().isEmpty() && !overPanel(x, y) && !book.contains(x, y);
        var target = free && !stirring() ? pick(x, y) : null;
        station.hoverBody = target == null ? null : target.body();
        station.hoverSlot = target == null || target.body() != null ? -1 : target.slot();
        // o graveto continua aceso enquanto é segurado
        station.hoverStick = (gesture && moved) || (free && target == null && HandsOnVineryClient.stickHit(station, x, y));
    }

    protected boolean overBook(double x, double y) {
        return book.contains(x, y);
    }

    /** Cursor sobre a bebida: clicar retira o que foi dissolvido. */
    protected boolean overDrink(double x, double y) {
        return false;
    }

    protected abstract int outputSlot();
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
        for (int i = 0; i < 36; i++) {
            int x = panelX() + (i % 9) * SLOT;
            int y = panelY() + (i < 9 ? 3 * SLOT + 4 : (i / 9 - 1) * SLOT);
            boolean hover = slotAt(mouseX, mouseY) == i;
            context.fill(x, y, x + 17, y + 17, i == held ? 0xC07A5C2E : hover ? 0xB05A4030 : 0x8C1E140C);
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
        if (overMachine(x, y)) send(-1, true, held, all); // o servidor escolhe o lugar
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
        if (book.contains(x, y)) {
            held = -1;
            if (button == 0) book.press(x, y); // clique ou arraste: decide ao soltar
            return true;
        }
        if (held >= 0) { // modo clicar-e-clicar; direito coloca 1 e continua segurando
            drop(x, y, button == 0 && hasShiftDown());
            if (button == 0) held = -1;
            return true;
        }
        if (zoneAt(x, y) < 0 && !overWorkArea(x, y) && !HandsOnVineryClient.stickHit(station, x, y)) {
            return false;
        }
        if (button == 1) { // retirar o item sob o cursor, ou algo da bebida
            int zone = zoneAt(x, y);
            if (zone >= 0 || overDrink(x, y)) {
                send(zone, false, client.player.getInventory().selectedSlot, hasShiftDown());
            }
            return true;
        }
        if (station.barrel) { // graveto livre: segue o mouse
            gesture = true;
            moved = false;
            pressX = x;
            pressY = y;
            gripX = 0;
            gripZ = 0;
            if (HandsOnVineryClient.stickHit(station, x, y)) { // agarrado pela haste: não dá salto
                StationCameraManager.hitPlane(x, y, HandsOnVineryClient.stickPlane(station)).ifPresent(point -> {
                    double[] local = HandsOnVineryClient.stickLocal(station, point);
                    gripX = station.stickX - local[0];
                    gripZ = station.stickZ - local[1];
                });
            }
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
        if (book.pressed()) {
            book.drag(x, y);
            return true;
        }
        if (!gesture || button != 0) return held >= 0;
        if (station.barrel) {
            if (Math.hypot(x - pressX, y - pressY) > 3) moved = true;
            if (moved) {
                station.grabbed = true;
                StationCameraManager.hitPlane(x, y, HandsOnVineryClient.stickPlane(station))
                        .ifPresent(point -> HandsOnVineryClient.aimStick(station, point, gripX, gripZ));
            }
            return true;
        }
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
        if (book.pressed() && button == 0) {
            book.release(x, y);
            return true;
        }
        if (button != 0) return true;
        if (gesture) {
            gesture = false;
            station.grabbed = false;
            if (!moved) { // clique sem girar: pegar o resultado ou colocar o item da mão
                int zone = zoneAt(x, y);
                int hand = client.player.getInventory().selectedSlot;
                boolean empty = client.player.getInventory().getStack(hand).isEmpty();
                if (zone >= 0 && (zone == outputSlot() || empty)) send(zone, false, hand, hasShiftDown());
                else if (!empty) send(-1, true, hand, hasShiftDown());
                else if (overDrink(x, y)) send(-1, false, hand, hasShiftDown());
            }
        } else if (held >= 0 && !overPanel(x, y) && !book.contains(x, y)) {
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
                || !station.valid(client.world) || HandsOnVineryClient.stale(station)) {
            close();
        }
    }

    @Override
    public void removed() {
        HandsOnVineryClient.closeStation(station);
        StationCameraManager.close();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        if (book.contains(mouseX, mouseY)) {
            book.scroll(amount);
            return true;
        }
        if (amount != 0) selectSlot(Math.floorMod(client.player.getInventory().selectedSlot - (int) Math.signum(amount), 9));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_R) { // abre e fecha o livro de receitas
            book.toggle();
            return true;
        }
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

    /** Pequeno indicador de progresso flutuando junto ao bloco. */
    protected void drawBadge(DrawContext context, Vec3d anchor, int value, int max) {
        if (value <= 0 || max <= 0) return;
        double[] at = StationCameraManager.projectToScreen(anchor);
        if (at == null) return;
        String text = Math.min(100, value * 100 / max) + "%";
        int half = textRenderer.getWidth(text) / 2 + 3;
        int x = (int) at[0], y = (int) at[1];
        context.fill(x - half, y - 6, x + half, y + 6, 0xA02A1A10);
        context.drawCenteredTextWithShadow(textRenderer, text, x, y - 4, 0xFFF4E3B2);
    }

    /** Nome do item sob o cursor, depois o inventário e o item arrastado. */
    protected void drawScreen(DrawContext context, int mouseX, int mouseY) {
        hover(mouseX, mouseY);
        drawInventory(context, mouseX, mouseY);
        int zone = zoneAt(mouseX, mouseY);
        var items = HandsOnVineryClient.items(station);
        if (zone >= 0 && items != null && heldStack().isEmpty() && !stirring()) {
            context.drawItemTooltip(textRenderer, items.get(zone), mouseX, mouseY);
        }
        book.render(context, textRenderer, width, height, mouseX, mouseY);
        drawCursor(context, mouseX, mouseY);
    }
}
