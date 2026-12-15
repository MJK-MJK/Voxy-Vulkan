package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import java.nio.ByteBuffer;

final class PearlTextureResource implements VoxyTexture {
    private final GpuTexture texture;
    private final int width;
    private final int height;
    private final int levels;
    private final GpuFormat format;

    PearlTextureResource(int glFormat, int levels, int width, int height, String label) {
        this(VoxyFormats.toPearl(glFormat), levels, width, height, label);
    }

    PearlTextureResource(GpuFormat format, int levels, int width, int height, String label) {
        this.width = width;
        this.height = height;
        this.levels = levels;
        this.format = format;
        this.texture = VoxyGpu.device().createTexture(label, VoxyFormats.textureUsage(),
            this.format, width, height, 1, levels);
    }

    @Override
    public int width() {
        return this.width;
    }

    @Override
    public int height() {
        return this.height;
    }

    @Override
    public int levels() {
        return this.levels;
    }

    @Override
    public GpuFormat format() {
        return this.format;
    }

    @Override
    public GpuTexture pearl() {
        return this.texture;
    }

    @Override
    public VoxyTextureView createView() {
        return createView(0, this.levels);
    }

    @Override
    public VoxyTextureView createView(int baseLevel, int levelCount) {
        GpuTextureView view = VoxyGpu.device().createTextureView(this.texture, baseLevel, levelCount);
        int viewWidth = Math.max(1, this.width >> baseLevel);
        int viewHeight = Math.max(1, this.height >> baseLevel);
        return new VoxyTextureView() {
            @Override
            public int width() { return viewWidth; }

            @Override
            public int height() { return viewHeight; }

            @Override
            public GpuFormat format() { return PearlTextureResource.this.format(); }

            @Override
            public GpuTextureView pearl() { return view; }

            @Override
            public void close() {
                if (!view.isClosed()) view.close();
            }
        };
    }

    @Override
    public void upload(int level, ByteBuffer data) {
        upload(level, 0, 0, Math.max(1, this.width >> level), Math.max(1, this.height >> level), data);
    }

    @Override
    public void upload(int level, int x, int y, int width, int height, ByteBuffer data) {
        ByteBuffer src = data.duplicate();
        var encoder = VoxyGpu.device().createCommandEncoder();
        encoder.writeToTexture(this.texture, src, level, 0, x, y, width, height);
        encoder.submit();
    }

    @Override
    public void close() {
        if (!this.texture.isClosed()) this.texture.close();
    }
}
