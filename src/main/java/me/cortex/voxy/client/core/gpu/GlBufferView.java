package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.gl.GlBuffer;

import java.nio.ByteBuffer;

/**
 * Non-owning {@link VoxyBuffer} view over an existing {@link GlBuffer}.
 *
 * <p>Used to migrate core rendering classes that still construct raw GL
 * buffers onto the backend-neutral interface without changing GL behaviour.</p>
 */
public final class GlBufferView implements VoxyBuffer {
    private final GlBuffer buffer;

    public GlBufferView(GlBuffer buffer) {
        this.buffer = buffer;
    }

    public static GlBufferView of(GlBuffer buffer) {
        return new GlBufferView(buffer);
    }

    public GlBuffer buffer() {
        return this.buffer;
    }

    @Override public long size() { return this.buffer.size(); }
    @Override public boolean isClosed() { return this.buffer.isFreed(); }
    @Override public int glId() { return this.buffer.id; }
    @Override public GlBuffer glBuffer() { return this.buffer; }
    @Override public void upload(ByteBuffer data, long offset) {
        org.lwjgl.opengl.GL45C.glNamedBufferSubData(this.buffer.id, offset, data.duplicate());
    }
    @Override public void zero() { this.buffer.zero(); }
    @Override public void zeroRange(long offset, long size) { this.buffer.zeroRange(offset, size); }
    @Override public void fill(int value) { this.buffer.fill(value); }
    @Override public void clearUInt(long offset, int value) {
        GlBufferResource.scratchPut(value);
        org.lwjgl.opengl.GL45C.nglClearNamedBufferSubData(this.buffer.id, org.lwjgl.opengl.GL30C.GL_R32UI,
            offset, 4, org.lwjgl.opengl.GL31C.GL_RED_INTEGER, org.lwjgl.opengl.GL11.GL_UNSIGNED_INT,
            GlBufferResource.scratchAddress());
    }
    @Override public void close() { /* non-owning */ }
}
