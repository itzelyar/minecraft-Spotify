package com.tunebox;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The covers of songs and playlists. They are made small and square, and only the newest ones are kept. */
final class Pictures {
    static final int SIZE = 128;
    private static final int KEEP = 80;
    private static final Map<String, Identifier> READY = new LinkedHashMap<>(16, 0.75F, true);
    private static final Set<String> ASKED = new HashSet<>();
    private static int count;

    private Pictures() {}

    /** The cover of this song, or null. */
    static Identifier ofSong(String key) { return READY.get("song:" + key); }

    /** The picture behind this link. It is loaded when somebody asks for the first time. */
    static Identifier ofLink(String link) {
        if (link.isEmpty()) return null;
        Identifier ready = READY.get(link);
        if (ready == null && ASKED.add(link)) Links.load(link, data -> put(link, data));
        return ready;
    }

    static void song(String key, byte[] data) { put("song:" + key, data); }

    /** Not in the game's thread, because it takes a moment. */
    private static void put(String name, byte[] data) {
        BufferedImage small;
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
            if (image == null) return;
            int side = Math.min(image.getWidth(), image.getHeight());
            int x = (image.getWidth() - side) / 2, y = (image.getHeight() - side) / 2;
            small = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = small.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(image, 0, 0, SIZE, SIZE, x, y, x + side, y + side, null);
            g.dispose();
        } catch (Exception e) {
            Tunebox.LOGGER.debug("Can't read a picture", e);
            return;
        }
        Player.later(() -> {
            NativeImage pixels = new NativeImage(SIZE, SIZE, false);
            for (int py = 0; py < SIZE; py++) for (int px = 0; px < SIZE; px++) pixels.setPixel(px, py, small.getRGB(px, py) | 0xFF000000);
            Identifier id = Tunebox.id("cover/" + count++);
            var textures = Minecraft.getInstance().getTextureManager();
            textures.register(id, new DynamicTexture(() -> "Tunebox cover", pixels));
            Identifier old = READY.put(name, id);
            if (old != null) textures.release(old);
            while (READY.size() > KEEP) {
                var oldest = READY.entrySet().iterator().next();
                READY.remove(oldest.getKey());
                ASKED.remove(oldest.getKey());
                textures.release(oldest.getValue());
            }
        });
    }
}
