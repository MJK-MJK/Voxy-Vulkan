package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.rendering.util.DownloadStream;
import me.cortex.voxy.client.core.rendering.util.UploadStream;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * OpenGL staging implementation. Delegates to the original PBO-based
 * {@link UploadStream}/{@link DownloadStream} singletons so the OpenGL path
 * is unchanged byte-for-byte.
 */
final class GlStaging implements VoxyStaging {
    private static final int UPLOAD_SIZE = 1 << 26;
    private final VoxyBuffer uploadView = new UploadBufferView();

    @Override
    public long rawUploadAddress(int size) {
        return UploadStream.INSTANCE.rawUploadAddress(size);
    }

    @Override
    public long uploadBaseAddress() {
        return UploadStream.INSTANCE.getBaseAddress();
    }

    @Override
    public VoxyBuffer uploadBuffer() {
        return this.uploadView;
    }

    @Override
    public long upload(VoxyBuffer target, long targetOffset, long size) {
        return UploadStream.INSTANCE.upload(glBuffer(target), targetOffset, size);
    }

    @Override
    public void commit() {
        UploadStream.INSTANCE.commit();
    }

    @Override
    public void tick() {
        UploadStream.INSTANCE.tick();
    }

    @Override
    public void downloadTick() {
        DownloadStream.INSTANCE.tick();
    }

    @Override
    public void download(VoxyBuffer source, long offset, long size, LongBiConsumer consumer) {
        DownloadStream.INSTANCE.download(glBuffer(source), offset, size,
            (ptr, sz) -> consumer.accept(ptr, sz));
    }

    @Override
    public void flushWaitClear() {
        DownloadStream.INSTANCE.flushWaitClear();
    }

    private static GlBuffer glBuffer(VoxyBuffer buffer) {
        if (buffer instanceof GlBufferView view) return view.buffer();
        if (buffer instanceof GlBufferResource resource) return resource.buffer();
        throw new UnsupportedOperationException("OpenGL staging requires a GL-backed buffer");
    }

    /** Non-owning view over the upload stream's persistent PBO. */
    private static final class UploadBufferView implements VoxyBuffer {
        @Override public long size() { return UPLOAD_SIZE; }
        @Override public boolean isClosed() { return false; }
        @Override public int glId() { return UploadStream.INSTANCE.getRawBufferId(); }
        @Override public void upload(ByteBuffer data, long offset) { throw new UnsupportedOperationException(); }
        @Override public void zero() { throw new UnsupportedOperationException(); }
        @Override public void fill(int value) { throw new UnsupportedOperationException(); }
        @Override public void close() { /* stream owns the buffer */ }
    }
}
