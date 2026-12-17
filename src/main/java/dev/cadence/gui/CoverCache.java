package dev.cadence.gui;

import dev.cadence.net.Audius;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloads cover art, shrinks it to 64x64 and uploads it as a GPU texture.
 * Version-sensitive calls (NativeImage / DynamicTexture / TextureManager) are all in {@link #register}.
 */
public final class CoverCache {
    public static final int SIZE = 64;
    private static final Object LOADING = new Object(), FAILED = new Object();

    private final Map<String, Object> state = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "Cadence-Covers");
        t.setDaemon(true);
        return t;
    });
    private int counter;

    static {
        System.setProperty("java.awt.headless", "true");
    }

    /** Returns the texture id once loaded, otherwise null (and starts loading). */
    public Identifier get(String url) {
        if (url == null || url.isBlank()) return null;
        Object s = state.get(url);
        if (s instanceof Identifier id) return id;
        if (s == null && state.putIfAbsent(url, LOADING) == null) {
            pool.execute(() -> {
                try {
                    int[] px = download(url);
                    Minecraft.getInstance().execute(() -> register(url, px));
                } catch (Throwable t) {
                    state.put(url, FAILED);
                }
            });
        }
        return null;
    }

    private static int[] download(String url) throws Exception {
        try (InputStream in = Audius.openImage(url)) {
            BufferedImage src = ImageIO.read(in);
            if (src == null) throw new IllegalStateException("unsupported image");
            int w = src.getWidth(), h = src.getHeight();
            int[] out = new int[SIZE * SIZE];
            for (int dy = 0; dy < SIZE; dy++) {
                int y0 = dy * h / SIZE, y1 = Math.max(y0 + 1, (dy + 1) * h / SIZE);
                for (int dx = 0; dx < SIZE; dx++) {
                    int x0 = dx * w / SIZE, x1 = Math.max(x0 + 1, (dx + 1) * w / SIZE);
                    long r = 0, g = 0, b = 0;
                    int n = 0;
                    for (int y = y0; y < y1; y++) {
                        for (int x = x0; x < x1; x++) {
                            int c = src.getRGB(Math.min(x, w - 1), Math.min(y, h - 1));
                            r += (c >> 16) & 0xFF;
                            g += (c >> 8) & 0xFF;
                            b += c & 0xFF;
                            n++;
                        }
                    }
                    out[dy * SIZE + dx] = 0xFF000000 | ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (b / n);
                }
            }
            return out;
        }
    }

    private void register(String url, int[] px) {
        try {
            NativeImage img = new NativeImage(SIZE, SIZE, true);
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) img.setPixel(x, y, px[y * SIZE + x]); // ARGB
            }
            Identifier id = Identifier.fromNamespaceAndPath("cadence", "cover/" + (counter++));
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "cadence cover", img));
            state.put(url, id);
        } catch (Throwable t) {
            System.err.println("[Cadence] Cover texture failed: " + t);
            state.put(url, FAILED);
        }
    }
}
