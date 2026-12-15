package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import me.cortex.voxy.client.core.gl.GlBuffer;

import java.nio.ByteBuffer;

/**
 * Backend-neutral GPU buffer resource.
 *
 * <p>The OpenGL implementation exposes {@link #glId()}; the RenderPearl/Vulkan
 * implementation exposes {@link #pearl()}. Higher layers can migrate to this
 * interface without changing the OpenGL path.</p>
 */
public interface VoxyBuffer extends AutoCloseable {
    long size();

    boolean isClosed();

    default GpuBuffer pearl() {
        throw new UnsupportedOperationException("This buffer is not backed by RenderPearl");
    }

    default int glId() {
        throw new UnsupportedOperationException("This buffer is not backed by OpenGL");
    }

    default GlBuffer glBuffer() {
        throw new UnsupportedOperationException("This buffer is not backed by OpenGL");
    }

    void upload(ByteBuffer data, long offset);

    void zero();

    /** Zero a byte range inside the buffer. */
    default void zeroRange(long offset, long size) {
        zero();
    }

    void fill(int value);

    /** Write a single unsigned-int value at a byte offset (used for counters). */
    default void clearUInt(long offset, int value) {
        ByteBuffer data = ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder());
        data.putInt(value).flip();
        upload(data, offset);
    }

    @Override
    void close();
}
