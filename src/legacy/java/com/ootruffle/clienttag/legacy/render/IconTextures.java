package com.ootruffle.clienttag.legacy.render;

import com.ootruffle.clienttag.platform.Platform;
import com.ootruffle.clienttag.render.ClientIcon;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.EnumMap;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/**
 * Loads each {@link ClientIcon} into a dynamic texture on first use and draws it tinted. The image
 * is the icon's {@link ClientIcon#texture} from the topmost resource pack that has it (ours, if no
 * pack replaces it), painted in code if that can't be read.
 */
final class IconTextures {

    private static final int TEXTURE_SIZE = ClientIcon.TEXTURE_SIZE;
    private static final Map<ClientIcon, ResourceLocation> TEXTURES = new EnumMap<>(ClientIcon.class);
    // Render thread only. glGetFloat needs a direct buffer of at least 16 floats.
    private static final FloatBuffer FONT_COLOR = BufferUtils.createFloatBuffer(16);

    private static boolean listening;

    private IconTextures() {}

    /** Draws the icon at (x, y), size x size, tinted with its RGB color. */
    static void draw(ClientIcon.Tinted tinted, int x, int y, int size, float alpha) {
        final Minecraft mc = Minecraft.getMinecraft();
        final int color = tinted.color();
        final float r = (color >> 16 & 0xFF) / 255.0F;
        final float g = (color >> 8 & 0xFF) / 255.0F;
        final float b = (color & 0xFF) / 255.0F;
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
        GlStateManager.color(r, g, b, alpha);
        mc.getTextureManager().bindTexture(texture(mc, tinted.icon()));
        Gui.drawScaledCustomSizeModalRect(x, y, 0, 0, TEXTURE_SIZE, TEXTURE_SIZE, size, size, TEXTURE_SIZE, TEXTURE_SIZE);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /**
     * Draws the icon at (x, y) in the middle of a FontRenderer draw. Uses raw GL inside a pushed
     * attribute state rather than GlStateManager, so the font's color and blend state are exactly
     * as they were for the next character.
     * <p>
     * The tint goes into each vertex rather than the current GL color: renderers that replace
     * vanilla's vertex drawing (e.g. Argentum) take the color from GlStateManager's cache, which
     * raw GL never touches, so the icon would come out in the text's color.
     */
    static void drawInline(ClientIcon.Tinted tinted, float x, float y, int size, float alpha) {
        final Minecraft mc = Minecraft.getMinecraft();
        final int color = tinted.color();
        final int r = color >> 16 & 0xFF, g = color >> 8 & 0xFF, b = color & 0xFF;
        final int a = Math.round(Math.max(0.0F, Math.min(1.0F, alpha)) * 255.0F);
        mc.getTextureManager().bindTexture(texture(mc, tinted.icon()));
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, FONT_COLOR);
        GL11.glPushAttrib(GL11.GL_CURRENT_BIT | GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        final Tessellator tessellator = Tessellator.getInstance();
        final WorldRenderer worldRenderer = tessellator.getWorldRenderer();
        worldRenderer.begin(7, DefaultVertexFormats.POSITION_TEX_COLOR);
        worldRenderer.pos(x, y + size, 0.0D).tex(0.0D, 1.0D).color(r, g, b, a).endVertex();
        worldRenderer.pos(x + size, y + size, 0.0D).tex(1.0D, 1.0D).color(r, g, b, a).endVertex();
        worldRenderer.pos(x + size, y, 0.0D).tex(1.0D, 0.0D).color(r, g, b, a).endVertex();
        worldRenderer.pos(x, y, 0.0D).tex(0.0D, 0.0D).color(r, g, b, a).endVertex();
        tessellator.draw();
        GL11.glPopAttrib();
        // Drawing with a color array resets GlStateManager's cached color; put the font's back
        // through it, so the cache and GL agree for the rest of the text.
        GlStateManager.color(FONT_COLOR.get(0), FONT_COLOR.get(1), FONT_COLOR.get(2), FONT_COLOR.get(3));
    }

    private static ResourceLocation texture(Minecraft mc, ClientIcon icon) {
        if (!listening) {
            listening = true;
            Platform.get().onResourceReload(() -> {
                for (ResourceLocation old : TEXTURES.values()) {
                    mc.getTextureManager().deleteTexture(old);
                }
                TEXTURES.clear();
            });
        }
        ResourceLocation texture = TEXTURES.get(icon);
        if (texture == null) {
            final BufferedImage image = load(mc, icon);
            final DynamicTexture dynamicTexture;
            if (image != null) {
                dynamicTexture = new DynamicTexture(image);
            } else {
                dynamicTexture = new DynamicTexture(TEXTURE_SIZE, TEXTURE_SIZE);
                icon.paint(dynamicTexture.getTextureData());
                dynamicTexture.updateDynamicTexture();
            }
            texture = mc.getTextureManager().getDynamicTextureLocation("clienttag_" + icon.id(), dynamicTexture);
            TEXTURES.put(icon, texture);
        }
        return texture;
    }

    /** The icon's texture from the resource packs, centered on a square, or null if there's none to use. */
    private static BufferedImage load(Minecraft mc, ClientIcon icon) {
        final BufferedImage image;
        try (InputStream in = mc.getResourceManager().getResource(new ResourceLocation("clienttag", icon.texture())).getInputStream()) {
            image = ImageIO.read(in);
        } catch (IOException e) {
            LogManager.getLogger("ClientTag").warn("Couldn't load {}: {}", icon.texture(), e.toString());
            return null;
        }
        if (image == null) {
            LogManager.getLogger("ClientTag").warn("{} isn't an image", icon.texture());
            return null;
        }
        // Our own glyph textures are a ninth wider than the icon, for Argentum (see IconArt#main).
        final int height = image.getHeight();
        final int width = image.getWidth() * 8 == height * 9 ? height : image.getWidth();
        final int size = Math.max(width, height);
        // Drawing doesn't smooth textures, so big ones are shrunk smoothly here; small ones keep their pixels.
        final int side = Math.min(size, TEXTURE_SIZE);
        final double scale = (double) side / size;
        final int w = Math.max(1, (int) Math.round(width * scale)), h = Math.max(1, (int) Math.round(height * scale));
        final int x = (side - w) / 2, y = (side - h) / 2;
        final BufferedImage square = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = square.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(image, x, y, x + w, y + h, 0, 0, width, height, null);
        g.dispose();
        return square;
    }

}
