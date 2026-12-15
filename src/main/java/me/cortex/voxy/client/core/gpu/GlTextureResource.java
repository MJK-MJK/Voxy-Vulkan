package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import me.cortex.voxy.client.core.gl.GlTexture;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL45C.glTextureSubImage2D;

final class GlTextureResource implements VoxyTexture {
    private final GlTexture texture;
    private final GpuFormat format;

    GlTextureResource(int glFormat, int levels, int width, int height, String label) {
        this.texture = new GlTexture().store(glFormat, levels, width, height).name(label);
        this.format = VoxyFormats.toPearl(glFormat);
    }

    @Override
    public int width() {
        return this.texture.getWidth();
    }

    @Override
    public int height() {
        return this.texture.getHeight();
    }

    @Override
    public int levels() {
        return this.texture.getLevels();
    }

    @Override
    public GpuFormat format() {
        return this.format;
    }

    @Override
    public int glId() {
        return this.texture.id;
    }

    @Override
    public VoxyTextureView createView() {
        return createView(0, this.levels());
    }

    @Override
    public VoxyTextureView createView(int baseLevel, int levelCount) {
        GlTexture view = this.texture.createView();
        int viewWidth = Math.max(1, this.width() >> baseLevel);
        int viewHeight = Math.max(1, this.height() >> baseLevel);
        return new VoxyTextureView() {
            @Override
            public int width() {
                return viewWidth;
            }

            @Override
            public int height() {
                return viewHeight;
            }

            @Override
            public GpuFormat format() {
                return GlTextureResource.this.format();
            }

            @Override
            public int glId() {
                return view.id;
            }

            @Override
            public void close() {
                if (!view.isFreed()) view.free();
            }
        };
    }

    @Override
    public void upload(int level, ByteBuffer data) {
        upload(level, 0, 0, Math.max(1, this.width() >> level), Math.max(1, this.height() >> level), data);
    }

    @Override
    public void upload(int level, int x, int y, int width, int height, ByteBuffer data) {
        ByteBuffer src = data.duplicate();
        glTextureSubImage2D(this.texture.id, level, x, y, width, height,
            this.texture.getPixelTransferFormat(), this.texture.getPixelDataFormat(), src);
    }

    @Override
    public void close() {
        if (!this.texture.isFreed()) this.texture.free();
    }
}
