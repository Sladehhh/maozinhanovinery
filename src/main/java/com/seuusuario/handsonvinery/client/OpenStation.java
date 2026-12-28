package com.seuusuario.handsonvinery.client;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Um barril ou prensa com a tampa retirada. Enquanto está aberto, o bloco vira ar só no
 * cliente e a versão aberta é desenhada no lugar. Funciona com qualquer renderizador
 * (inclusive Sodium). O servidor continua com o bloco intacto.
 */
public final class OpenStation {
    private static final int FLAGS = Block.NOTIFY_LISTENERS | Block.FORCE_STATE;
    private static final float LIFT_NANOS = 420_000_000f;
    private static final float CLOSE_NANOS = 300_000_000f;
    private static final long LINGER_NANOS = 250_000_000L;

    final BlockPos pos;
    final boolean barrel;
    /** Direção do bloco (gira o modelo) e lado de onde a câmera olha. */
    final Direction facing;
    final Direction view;
    /** 0 = tampa da prensa retirada, 1 = descida sobre a fruta. */
    float plate;
    /** Ingredientes soltos dentro do bloco. */
    final ItemPhysics physics;
    /** Falso até os itens que já estavam lá serem colocados. */
    boolean filled;
    float lastAngle;
    /** Quanto a superfície do líquido já girou junto com o graveto. */
    double flow;
    /** O que está sob o mouse, definido pela tela. */
    ItemPhysics.Body hoverBody;
    int hoverSlot = -1;
    boolean hoverStick;
    /** Graveto: posição, velocidade e para onde o mouse o leva (x à direita da câmera, z para ela). */
    double stickX = 0.17, stickZ, stickVX, stickVZ;
    double targetX = 0.17, targetZ;
    boolean grabbed;
    double travel;
    long lastStir;
    final float[] slotGlow = new float[6];
    float stickGlow;
    long lastGlow = System.nanoTime();
    /** Altura atual do líquido (sobe aos poucos), ou -1 se seco. */
    double level = -1;
    long lastPhysics = System.nanoTime();

    /** Um bloco que atrapalhava a visão: guardado para voltar igual. */
    record Ghost(BlockState state, NbtCompound data) {}

    /** Blocos em volta escondidos enquanto a estação está aberta (desenhados transparentes). */
    final Map<BlockPos, Ghost> ghosts = new LinkedHashMap<>();

    private BlockState original;
    private BlockState originalUpper;
    final long opened = System.nanoTime();
    private long closed;
    private long lastFrame = System.nanoTime();
    private float liftAtClose;
    private boolean restored;

    OpenStation(World world, BlockPos pos, boolean barrel, Direction facing, Direction view) {
        this.pos = pos.toImmutable();
        this.physics = barrel ? new ItemPhysics(0.375, 0.4375, 3 / 16.0, 1.0)
                : new ItemPhysics(0.215, 0.215, 0.625, 1.0);
        this.barrel = barrel;
        this.facing = facing;
        this.view = view;
        this.original = world.getBlockState(pos);
        this.originalUpper = barrel ? null : world.getBlockState(pos.up());
    }

    void addGhost(World world, BlockPos at) {
        BlockEntity entity = world.getBlockEntity(at);
        ghosts.put(at.toImmutable(), new Ghost(world.getBlockState(at), entity == null ? null : entity.createNbt()));
    }

    /** A posição é a da estação (ou a metade de cima da prensa)? */
    boolean isOwn(BlockPos at) {
        return at.equals(pos) || (!barrel && at.equals(pos.up()));
    }

    /** Há um bloco onde a tampa ficaria encostada. */
    boolean sideTaken;

    /** Falso se outro bloco apareceu no lugar. */
    boolean valid(World world) {
        BlockState state = world.getBlockState(pos);
        return state.isAir() || state.isOf(original.getBlock());
    }

    /** Chamado a cada tick: esconde o bloco (de novo, se o servidor o reenviou). */
    void hide(World world) {
        if (closed != 0 && restored) return;
        original = hide(world, pos, original);
        if (!barrel) originalUpper = hide(world, pos.up(), originalUpper);
        for (var entry : ghosts.entrySet()) {
            Ghost ghost = entry.getValue();
            BlockState now = world.getBlockState(entry.getKey());
            if (now.isAir() || !now.isOf(ghost.state().getBlock())) continue;
            BlockEntity entity = world.getBlockEntity(entry.getKey()); // o servidor pode ter atualizado
            entry.setValue(new Ghost(now, entity == null ? ghost.data() : entity.createNbt()));
            world.setBlockState(entry.getKey(), Blocks.AIR.getDefaultState(), FLAGS);
        }
    }

    private static BlockState hide(World world, BlockPos at, BlockState saved) {
        BlockState now = world.getBlockState(at);
        if (now.isAir() || !now.isOf(saved.getBlock())) return saved;
        world.setBlockState(at, Blocks.AIR.getDefaultState(), FLAGS);
        return now;
    }

    void restore(World world) {
        if (restored) return;
        restored = true;
        if (world.getBlockState(pos).isAir()) world.setBlockState(pos, original, FLAGS);
        if (!barrel && world.getBlockState(pos.up()).isAir()) {
            world.setBlockState(pos.up(), originalUpper, FLAGS);
        }
        ghosts.forEach((at, ghost) -> {
            if (!world.getBlockState(at).isAir()) return;
            world.setBlockState(at, ghost.state(), FLAGS);
            BlockEntity entity = world.getBlockEntity(at); // placas, baús etc. recuperam os dados
            if (entity != null && ghost.data() != null) entity.readNbt(ghost.data());
        });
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

    void close(MinecraftClient client) {
        if (closed != 0) return;
        liftAtClose = lift();
        closed = System.nanoTime();
        sound(client, false);
    }

    /** Chamado a cada tick. Falso quando a animação de fechar terminou. */
    boolean update(World world) {
        if (closed == 0) {
            hide(world);
            return true;
        }
        long elapsed = System.nanoTime() - closed;
        if (elapsed >= CLOSE_NANOS) restore(world);
        else hide(world);
        // continua desenhando um instante para o chunk ter tempo de voltar
        return elapsed < CLOSE_NANOS + LINGER_NANOS;
    }

    void sound(MinecraftClient client, boolean open) {
        if (client.world == null) return;
        client.world.playSound(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                open ? SoundEvents.BLOCK_BARREL_OPEN : SoundEvents.BLOCK_BARREL_CLOSE,
                SoundCategory.BLOCKS, 0.8f, 1.0f, false);
    }
}
