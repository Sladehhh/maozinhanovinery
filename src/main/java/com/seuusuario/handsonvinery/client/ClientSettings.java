package com.seuusuario.handsonvinery.client;

import com.seuusuario.handsonvinery.HandsOnVineryPackets;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Liga e desliga o mod; fica salvo em config/handsonvinery.txt. */
final class ClientSettings {
    private static boolean enabled = true;

    static boolean enabled() {
        return enabled;
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("handsonvinery.txt");
    }

    static void load() {
        try {
            if (Files.exists(file())) enabled = !Files.readString(file()).trim().equals("enabled=false");
        } catch (IOException e) {
            enabled = true; // sem conseguir ler, mantém o padrão
        }
    }

    static void toggle() {
        enabled = !enabled;
        try {
            Files.writeString(file(), "enabled=" + enabled);
        } catch (IOException e) {
            System.err.println("[handsonvinery] Não foi possível salvar a opção: " + e.getMessage());
        }
        if (MinecraftClient.getInstance().getNetworkHandler() != null) send();
    }

    /** O servidor precisa saber, para deixar o menu normal do Vinery abrir. */
    static void send() {
        var buf = PacketByteBufs.create();
        buf.writeBoolean(enabled);
        ClientPlayNetworking.send(HandsOnVineryPackets.PREFERENCE, buf);
    }

    private ClientSettings() {}
}
