package com.seuusuario.handsonvinery.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.PotionUtil;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cor de cada bebida. A "chave" é o tipo de suco do Vinery ("red_taiga"), o nome do item
 * ("cherry_wine") ou uma cor direta ("#RRGGBB").
 */
final class DrinkColors {
    private static final Map<String, Integer> NAMED = new HashMap<>();
    private static final Map<Item, String> FROM_ICON = new HashMap<>();
    private static final int DEFAULT = 0x8C1438;

    private static void put(int color, String... names) {
        for (String name : names) NAMED.put(name, color);
    }

    static {
        put(0x3B6FE0, "water");
        // uvas (tipos de suco do Vinery)
        put(0x8C1048, "red", "red_general");
        put(0xB3242E, "red_savanna", "jo_special_mixture");
        put(0x661259, "red_taiga");
        put(0xA80E66, "red_jungle");
        put(0xB00A18, "red_crimson", "crimson");
        put(0xDCD864, "white", "white_general");
        put(0xEDC247, "white_savanna");
        put(0xDBE59A, "white_taiga");
        put(0xB2D64D, "white_jungle");
        put(0x26B3A6, "white_warped", "warped");
        // maçã
        put(0xF29E1F, "apple");
        put(0xF7BD3C, "apple_wine");
        put(0xE0780F, "apple_cider");
        // vinhos e outras bebidas, pelo nome
        put(0x850819, "red_wine");
        put(0xCC1438, "cherry", "cherry_wine");
        put(0x9347B8, "chorus", "chorus_wine");
        put(0x4D081F, "noir_wine");
        put(0x2B0A1C, "bottle_mojang_noir");
        put(0xD9E8B0, "aegis_wine");
        put(0x702060, "bolvar_wine");
        put(0xB5175A, "chenet_wine");
        put(0xE8D27A, "clark_wine");
        put(0x6FBF3A, "creepers_crush");
        put(0xC4365E, "cristel_wine");
        put(0xCDE7D8, "eiswein");
        put(0xFFD23F, "glowing_wine");
        put(0xE7A6C4, "jellie_wine");
        put(0x5C8A2E, "kelp", "kelp_cider");
        put(0xC9486B, "lilitu_wine");
        put(0x7A2436, "magnetic_wine");
        put(0xB9A0E0, "mellohi_wine");
        put(0xF5A80F, "mead", "honey", "honey_bottle");
        put(0xF9C933, "solaris_wine");
        put(0x941A24, "stal_wine");
        put(0x7D0F2B, "strad_wine");
        put(0x93A85C, "villagers_fright");
    }

    /** Palavras para garrafas de outros mods. */
    private static final String[][] WORDS = {
            {"cherry", "cherry"}, {"chorus", "chorus"}, {"honey", "honey"}, {"mead", "mead"}, {"apple", "apple"},
            {"crimson", "crimson"}, {"warped", "warped"}, {"kelp", "kelp"}
    };
    private static final Object[][] MORE_WORDS = {
            {"melon", 0xE8414B}, {"tomato", 0xC92A1E}, {"strawberry", 0xE02B45}, {"berry", 0x9E1F4F},
            {"grape", 0x6A1B7A}, {"milk", 0xF2EFE4}, {"chocolate", 0x6B3A22}, {"cocoa", 0x6B3A22},
            {"carrot", 0xF07F14}, {"orange", 0xF59412}, {"pumpkin", 0xD9731A}, {"lemon", 0xF4E03A},
            {"white", 0xDCD864}, {"red", 0x850819}
    };

    /** Cor conhecida para um nome, ou null. */
    private static Integer byName(String path) {
        Integer color = NAMED.get(path);
        if (color != null) return color;
        // "red_savanna_grapejuice", "white_grape", "apple_mash" -> "red_savanna", "white", "apple"
        color = NAMED.get(path.replaceAll("_(grapejuice|grape|juice|mash)$", ""));
        if (color != null) return color;
        for (String[] word : WORDS) {
            if (path.contains(word[0])) return NAMED.get(word[1]);
        }
        for (Object[] word : MORE_WORDS) {
            if (path.contains((String) word[0])) return (Integer) word[1];
        }
        return null;
    }

    static float[] of(String key) {
        Integer color;
        if (key.startsWith("#")) {
            color = Integer.parseInt(key.substring(1), 16);
        } else {
            color = byName(key.substring(key.indexOf(':') + 1));
        }
        int rgb = color == null ? DEFAULT : color;
        return new float[]{(rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f};
    }

    /** Chave da bebida de um item. */
    static String key(MinecraftClient client, ItemStack stack) {
        if (stack.isOf(Items.POTION)) return hex(PotionUtil.getColor(stack));
        String path = Registries.ITEM.getId(stack.getItem()).getPath();
        if (byName(path) != null) return path;
        return FROM_ICON.computeIfAbsent(stack.getItem(), item -> fromIcon(client, stack));
    }

    /** Cor entre duas bebidas: t = 0 é a primeira, 1 é a segunda. */
    static String blend(String from, String to, float t) {
        float[] a = of(from), b = of(to);
        float k = Math.max(0, Math.min(1, t));
        return hex(Math.round((a[0] + (b[0] - a[0]) * k) * 255) << 16
                | Math.round((a[1] + (b[1] - a[1]) * k) * 255) << 8
                | Math.round((a[2] + (b[2] - a[2]) * k) * 255));
    }

    /** Média das chaves dadas (várias garrafas dissolvidas num barril sem suco). */
    static String mix(List<String> keys) {
        float r = 0, g = 0, b = 0;
        for (String key : keys) {
            float[] c = of(key);
            r += c[0];
            g += c[1];
            b += c[2];
        }
        int n = keys.size();
        return hex(Math.round(r / n * 255) << 16 | Math.round(g / n * 255) << 8 | Math.round(b / n * 255));
    }

    private static String hex(int color) {
        return String.format("#%06X", color & 0xFFFFFF);
    }

    /** Cor mais viva do ícone, para itens que não estão na tabela. */
    private static String fromIcon(MinecraftClient client, ItemStack stack) {
        Identifier sprite = client.getItemRenderer().getModel(stack, client.world, null, 0)
                .getParticleSprite().getContents().getId();
        var resource = client.getResourceManager()
                .getResource(new Identifier(sprite.getNamespace(), "textures/" + sprite.getPath() + ".png"));
        if (resource.isEmpty()) return hex(DEFAULT);
        try (InputStream stream = resource.get().getInputStream(); NativeImage image = NativeImage.read(stream)) {
            int size = image.getWidth();
            float r = 0, g = 0, b = 0, total = 0;
            for (int y = size / 3; y < size; y++) { // embaixo está o líquido; em cima, a rolha
                for (int x = 0; x < size; x++) {
                    int c = image.getColor(x, y); // ordem ABGR
                    if ((c >>> 24) < 200) continue;
                    int red = c & 255, green = c >> 8 & 255, blue = c >> 16 & 255;
                    int high = Math.max(red, Math.max(green, blue)), low = Math.min(red, Math.min(green, blue));
                    float weight = (high - low) * (high - low) + 1; // vidro e rótulo cinza pesam pouco
                    r += red * weight;
                    g += green * weight;
                    b += blue * weight;
                    total += weight;
                }
            }
            if (total == 0) return hex(DEFAULT);
            return hex(Math.round(r / total) << 16 | Math.round(g / total) << 8 | Math.round(b / total));
        } catch (IOException e) {
            System.err.println("[handsonvinery] Sem cor para " + sprite + ": " + e.getMessage());
            return hex(DEFAULT);
        }
    }

    private DrinkColors() {}
}
