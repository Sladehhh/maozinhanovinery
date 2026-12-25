package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.ApplePressAdapter;
import com.seuusuario.handsonvinery.VineryBarrelAdapter;
import net.minecraft.block.BlockState;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.satisfy.vinery.core.block.ApplePressBlock;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Um barril ou prensa com a tampa retirada (só no cliente). */
public final class OpenStation {
    /** Lido também pelas threads que montam os chunks. */
    private static final Set<BlockPos> HIDDEN = ConcurrentHashMap.newKeySet();
    private static final float LIFT_NANOS = 450_000_000f;
    private static final float CLOSE_NANOS = 300_000_000f;
    private static final long LINGER_NANOS = 250_000_000L;

    public static boolean isHidden(BlockPos pos) {
        return HIDDEN.contains(pos);
    }

    static void forgetAll() {
        HIDDEN.clear();
    }

    final BlockPos pos;
    final boolean barrel;
    /** Direção do bloco (gira o modelo) e lado de onde a câmera olha. */
    final Direction facing;
    final Direction view;
    /** 0 = tampa da prensa retirada, 1 = descida sobre a fruta. */
    float plate;

    private final long opened = System.nanoTime();
    private long closed;
    private long lastFrame = System.nanoTime();
    private float liftAtClose;
    private boolean restored;

    OpenStation(BlockPos pos, boolean barrel, Direction facing, Direction view) {
        this.pos = pos.toImmutable();
        this.barrel = barrel;
        this.facing = facing;
        this.view = view;
    }

    boolean matches(BlockState state) {
        if (barrel) {
            return VineryBarrelAdapter.isBarrel(state) && state.get(HorizontalFacingBlock.FACING) == facing;
        }
        return ApplePressAdapter.isPress(state) && state.get(ApplePressBlock.FACING) == facing;
    }

    float modelAngle() {
        return -(facing.asRotation() - (barrel ? 0 : 180));
    }

    /** Verdadeiro quando o modelo está girado 90° ou 270°. */
    boolean sideways() {
        return facing.getAxis() == Direction.Axis.X;
    }

    /** 0 = tampa no lugar, 1 = tampa retirada. */
    float lift() {
        long now = System.nanoTime();
        if (closed == 0) return MathHelper.clamp((now - opened) / LIFT_NANOS, 0f, 1f);
        return liftAtClose * MathHelper.clamp(1f - (now - closed) / CLOSE_NANOS, 0f, 1f);
    }

    void movePlate(boolean working) {
        long now = System.nanoTime();
        float step = Math.min(0.1f, (now - lastFrame) / 1.0e9f) * 3f;
        lastFrame = now;
        plate = MathHelper.clamp(plate + (working ? step : -step), 0f, 1f);
    }

    void hide(MinecraftClient client) {
        HIDDEN.add(pos);
        if (!barrel) HIDDEN.add(pos.up());
        rebuild(client);
        sound(client, true);
    }

    void close(MinecraftClient client) {
        if (closed != 0) return;
        liftAtClose = lift();
        closed = System.nanoTime();
        sound(client, false);
    }

    /** Falso quando a animação de fechar terminou. */
    boolean update(MinecraftClient client) {
        if (closed == 0) return true;
        long elapsed = System.nanoTime() - closed;
        if (elapsed >= CLOSE_NANOS) restore(client);
        // continua desenhando um instante para o chunk ter tempo de voltar
        return elapsed < CLOSE_NANOS + LINGER_NANOS;
    }

    void restore(MinecraftClient client) {
        if (restored) return;
        restored = true;
        HIDDEN.remove(pos);
        if (!barrel) HIDDEN.remove(pos.up());
        rebuild(client);
    }

    private void rebuild(MinecraftClient client) {
        client.worldRenderer.scheduleBlockRenders(pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY() + (barrel ? 0 : 1), pos.getZ());
    }

    private void sound(MinecraftClient client, boolean open) {
        if (client.world == null) return;
        client.world.playSound(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                open ? SoundEvents.BLOCK_BARREL_OPEN : SoundEvents.BLOCK_BARREL_CLOSE,
                SoundCategory.BLOCKS, 0.8f, 1.0f, false);
    }
}
