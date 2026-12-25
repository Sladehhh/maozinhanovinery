package com.seuusuario.handsonvinery.mixin;

import com.seuusuario.handsonvinery.client.OpenStation;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.render.chunk.ChunkRendererRegion;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ao montar o chunk, trata a estação aberta como ar: o bloco original some e a versão
 * aberta é desenhada no lugar. Vale também para o renderizador da Fabric API.
 */
@Mixin(ChunkRendererRegion.class)
public class ChunkRendererRegionMixin {
    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void handsonvinery$hideOpenStation(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (OpenStation.isHidden(pos)) cir.setReturnValue(Blocks.AIR.getDefaultState());
    }
}
