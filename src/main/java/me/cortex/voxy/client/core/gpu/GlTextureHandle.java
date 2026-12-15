package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import me.cortex.voxy.client.core.gl.GlTexture;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL45C.glTextureSubImage2D;

/** Non-owning {@link VoxyTexture} view over an existing raw GL texture. */
public final class GlTextureHandle implements VoxyTexture {
    private final GlTexture texture;

    public GlTextureHandle(GlTexture texture) {
        this.texture = texture;
    }

    public static VoxyTexture of(GlTexture texture) {
        return new GlTextureHandle(texture);
    }

    @Override public int width() { return texture.getWidth(); }
    @Override public int height() { return texture.getHeight(); }
    @Override public int levels() { return texture.getLevels(); }
    @Override public GpuFormat format() { return VoxyFormats.toPearl(0x8058); }
    @Override public int glId() { return texture.id; }
    @Override public VoxyTextureView createView() { return new GlTextureViewHandle(texture); }
    @Override public void upload(int level, ByteBuffer data) { upload(level, 0, 0, width() >> level, height() >> level, data); }
    @Override
    public void upload(int level, int x, int y, int width, int height, ByteBuffer data) {
        glTextureSubImage2D(texture.id, level, x, y, width, height,
            texture.getPixelTransferFormat(), texture.getPixelDataFormat(), data.duplicate());
    }
    @Override public void close() { /* non-owning */ }

    private static final class GlTextureViewHandle implements VoxyTextureView {
        private final GlTexture texture;
        GlTextureViewHandle(GlTexture texture) { this.texture = texture; }
        @Override public int width() { return texture.getWidth(); }
        @Override public int height() { return texture.getHeight(); }
        @Override public int glId() { return texture.id; }
        @Override public void close() {}
    }
}
