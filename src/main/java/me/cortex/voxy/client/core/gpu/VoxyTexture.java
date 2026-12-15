package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;

import java.nio.ByteBuffer;

/**
 * Backend-neutral 2D texture resource.
 */
public interface VoxyTexture extends AutoCloseable {
    int width();

    int height();

    int levels();

    GpuFormat format();

    default GpuTexture pearl() {
        throw new UnsupportedOperationException("This texture is not backed by RenderPearl");
    }

    default int glId() {
        throw new UnsupportedOperationException("This texture is not backed by OpenGL");
    }

    VoxyTextureView createView();

    default VoxyTextureView createView(int baseLevel, int levelCount) {
        return createView();
    }

    void upload(int level, ByteBuffer data);

    /** Upload a rectangular region of a mip level. */
    default void upload(int level, int x, int y, int width, int height, ByteBuffer data) {
        if (level == 0 && x == 0 && y == 0 && width == this.width() && height == this.height()) {
            upload(level, data);
            return;
        }
        throw new UnsupportedOperationException("Sub-region texture upload is not supported by this texture");
    }

    @Override
    void close();
}
