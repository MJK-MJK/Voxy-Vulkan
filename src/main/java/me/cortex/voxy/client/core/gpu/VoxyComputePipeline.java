package me.cortex.voxy.client.core.gpu;

import java.nio.ByteBuffer;

/**
 * Backend-neutral compute pipeline.
 *
 * <p>The call order mirrors the original OpenGL code exactly so migrated core
 * classes behave identically on the OpenGL path:
 * {@code bind() -> bindBuffer()/uniform1ui() -> dispatch()}.
 * Vulkan builds a compute pipeline from SPIR-V on the device RenderPearl owns
 * and records bindings into a descriptor set.</p>
 */
public interface VoxyComputePipeline extends AutoCloseable {
    enum DescriptorType {
        STORAGE_BUFFER,
        UNIFORM_BUFFER,
        STORAGE_IMAGE,
        SAMPLED_IMAGE,
        COMBINED_IMAGE_SAMPLER,
        SAMPLER
    }

    record Binding(int index, DescriptorType type) {}

    /** Binds the program (OpenGL) or prepares the pipeline (Vulkan). */
    void bind();

    void bindBuffer(int binding, VoxyBuffer buffer);

    default void bindBufferRange(int binding, VoxyBuffer buffer, long offset, long size) {
        bindBuffer(binding, buffer);
    }

    void bindTexture(int binding, VoxyTextureView view);

    default void bindTexture(int binding, VoxyTextureView view, VoxySampler sampler) {
        bindTexture(binding, view);
        bindSampler(binding, sampler);
    }

    void bindSampler(int binding, VoxySampler sampler);

    /** Scalar uint uniform (OpenGL) / push constant slot (Vulkan). */
    void uniform1ui(int location, int value);

    /** Supplies raw push constant data; used by shaders with packed uniform blocks. */
    void pushConstants(ByteBuffer data);

    void dispatch(int groupX, int groupY, int groupZ);

    void dispatchIndirect(VoxyBuffer buffer, long offset);

    @Override
    void close();
}
