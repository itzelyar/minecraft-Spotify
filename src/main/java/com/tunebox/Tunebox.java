package com.tunebox;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A music menu for Minecraft. The music plays in the browser, and this mod shows and controls it. */
public final class Tunebox implements ClientModInitializer {
    public static final String MODID = "tunebox";
    public static final Logger LOGGER = LoggerFactory.getLogger("Tunebox");

    static KeyMapping openKey;

    public static Identifier id(String path) { return Identifier.fromNamespaceAndPath(MODID, path); }

    @Override
    public void onInitializeClient() {
        Settings.load();
        Songs.prepare();
        KeyMapping.Category category = KeyMapping.Category.register(id("tunebox"));
        openKey = key("open", GLFW.GLFW_KEY_M, category);
        KeyMapping play = key("play", GLFW.GLFW_KEY_KP_5, category);
        KeyMapping next = key("next", GLFW.GLFW_KEY_KP_6, category);
        KeyMapping back = key("back", GLFW.GLFW_KEY_KP_4, category);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Player.tick();
            while (openKey.consumeClick()) client.gui.setScreen(new MusicScreen());
            while (play.consumeClick()) Player.send("toggle");
            while (next.consumeClick()) Player.send("next");
            while (back.consumeClick()) Player.send("back");
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> Player.stop());
        HudElementRegistry.addLast(id("song"), MusicHud::draw);
        Player.start();
    }

    private static KeyMapping key(String name, int key, KeyMapping.Category category) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping("key.tunebox." + name, InputConstants.Type.KEYSYM, key, category));
    }
}
