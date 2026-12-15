package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.gl.GlBuffer;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL45C.glNamedBufferSubData;
import static org.lwjgl.opengl.GL45C.nglClearNamedBufferSubData;
import static org.lwjgl.opengl.GL11.GL_UNSIGNED_INT;
import static org.lwjgl.opengl.GL30C.GL_R32UI;
import static org.lwjgl.opengl.GL31C.GL_RED_INTEGER;

final class GlBufferResource implements VoxyBuffer {
    private final GlBuffer buffer;

    GlBufferResource(long size, int flags, String label) {
        this.buffer = new GlBuffer(size, flags).name(label);
    }

    GlBuffer buffer() {
        return this.buffer;
    }

    @Override
    public long size() {
        return this.buffer.size();
    }

    @Override
    public boolean isClosed() {
        return this.buffer.isFreed();
    }

    @Override
    public int glId() {
        return this.buffer.id;
    }

    @Override
    public GlBuffer glBuffer() {
        return this.buffer;
    }

    @Override
    public void upload(ByteBuffer data, long offset) {
        ByteBuffer src = data.duplicate();
        if (src.remaining() == 0) return;
        glNamedBufferSubData(this.buffer.id, offset, src);
    }

    @Override
    public void zero() {
        this.buffer.zero();
    }

    @Override
    public void zeroRange(long offset, long size) {
        this.buffer.zeroRange(offset, size);
    }

    @Override
    public void fill(int value) {
        this.buffer.fill(value);
    }

    private static final long SCRATCH = org.lwjgl.system.MemoryUtil.nmemAlloc(4);

    static void scratchPut(int value) {
        org.lwjgl.system.MemoryUtil.memPutInt(SCRATCH, value);
    }

    static long scratchAddress() {
        return SCRATCH;
    }

    @Override
    public void clearUInt(long offset, int value) {
        scratchPut(value);
        nglClearNamedBufferSubData(this.buffer.id, GL_R32UI, offset, 4, GL_RED_INTEGER, GL_UNSIGNED_INT, SCRATCH);
    }

    @Override
    public void close() {
        if (!this.buffer.isFreed()) this.buffer.free();
    }
}
