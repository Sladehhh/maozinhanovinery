package com.seuusuario.handsonvinery.client;

import net.minecraft.client.model.Dilation;
import net.minecraft.client.model.ModelData;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.model.ModelPartBuilder;
import net.minecraft.client.model.ModelPartData;
import net.minecraft.client.model.ModelTransform;
import net.minecraft.client.model.TexturedModelData;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.MathHelper;

/** O modelo do livro de receitas do Hands-On Delight (licença MIT, ver LICENSE_handson_delight). */
final class RecipeBookModel {
    private final ModelPart root;

    RecipeBookModel() {
        ModelData data = new ModelData();
        ModelPartData parts = data.getRoot();
        parts.addChild("spine", ModelPartBuilder.create()
                .uv(28, 0).cuboid(0f, -5f, -1f, 0.25f, 10f, 2f, new Dilation(0f))
                .uv(0, 12).cuboid(0.25f, -3.25f, -1.25f, 0.25f, 0.5f, 2.5f, new Dilation(0f))
                .uv(7, 12).cuboid(0.25f, -0.25f, -1.25f, 0.25f, 0.5f, 2.5f, new Dilation(0f))
                .uv(14, 12).cuboid(0.25f, 2.75f, -1.25f, 0.25f, 0.5f, 2.5f, new Dilation(0f)),
                ModelTransform.pivot(0f, 0f, 0f));
        parts.addChild("front_cover", ModelPartBuilder.create()
                .uv(0, 0).cuboid(-6f, -5f, 0f, 6.25f, 10f, 0.25f, new Dilation(0.01f))
                .uv(21, 12).cuboid(-6f, -5f, 0f, 1f, 1f, 0.25f, new Dilation(0.05f))
                .uv(24, 12).cuboid(-6f, 4f, 0f, 1f, 1f, 0.25f, new Dilation(0.05f)),
                ModelTransform.pivot(0f, 0f, 1f));
        parts.addChild("back_cover", ModelPartBuilder.create()
                .uv(14, 0).cuboid(-6f, -5f, -0.25f, 6.25f, 10f, 0.25f, new Dilation(0.01f))
                .uv(21, 14).cuboid(-6f, -5f, -0.25f, 1f, 1f, 0.25f, new Dilation(0.05f))
                .uv(24, 14).cuboid(-6f, 4f, -0.25f, 1f, 1f, 0.25f, new Dilation(0.05f)),
                ModelTransform.pivot(0f, 0f, -1f));
        parts.addChild("front_pages", ModelPartBuilder.create()
                .uv(34, 0).cuboid(-6f, -4f, 0f, 6f, 8f, 1f, new Dilation(0f)), ModelTransform.pivot(0f, 0f, 0f));
        parts.addChild("back_pages", ModelPartBuilder.create()
                .uv(49, 0).cuboid(-6f, -4f, -1f, 6f, 8f, 1f, new Dilation(0f)), ModelTransform.pivot(0f, 0f, 0f));
        root = TexturedModelData.of(data, 64, 32).createModel();
    }

    /** openness: 0 = fechado, π/2 = aberto e plano. */
    void render(MatrixStack matrices, VertexConsumer buffer, float openness) {
        float offset = -MathHelper.sin(openness);
        root.getChild("front_cover").yaw = openness;
        root.getChild("back_cover").yaw = -openness;
        root.getChild("front_pages").yaw = openness;
        root.getChild("front_pages").pivotX = offset;
        root.getChild("back_pages").yaw = -openness;
        root.getChild("back_pages").pivotX = offset;
        root.render(matrices, buffer, 0xF000F0, OverlayTexture.DEFAULT_UV);
    }
}
