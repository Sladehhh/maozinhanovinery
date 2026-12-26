package com.seuusuario.handsonvinery.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public class SettingsScreen extends Screen {
    private final Screen parent;

    public SettingsScreen(Screen parent) {
        super(Text.translatable("handsonvinery.settings.title"));
        this.parent = parent;
    }

    private static Text label() {
        return Text.translatable(ClientSettings.enabled()
                ? "handsonvinery.settings.on" : "handsonvinery.settings.off");
    }

    @Override
    protected void init() {
        addDrawableChild(ButtonWidget.builder(label(), button -> {
            ClientSettings.toggle();
            button.setMessage(label());
        }).dimensions(width / 2 - 100, height / 2 - 10, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done"), button -> close())
                .dimensions(width / 2 - 100, height / 2 + 30, 200, 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, height / 2 - 40, 0xFFFFFF);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public void close() {
        client.setScreen(parent);
    }
}
