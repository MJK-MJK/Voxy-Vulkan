package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.textures.GpuSampler;

/**
 * Backend-neutral sampler resource.
 */
public interface VoxySampler extends AutoCloseable {
    default GpuSampler pearl() {
        throw new UnsupportedOperationException("This sampler is not backed by RenderPearl");
    }

    default int glId() {
        throw new UnsupportedOperationException("This sampler is not backed by OpenGL");
    }

    @Override
    void close();
}
