package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.VoxyBackend;

/**
 * Backend-neutral staging stream used by the compute-heavy core classes.
 *
 * <p>The OpenGL implementation delegates directly to the existing
 * {@code UploadStream}/{@code DownloadStream} singletons, keeping the OpenGL
 * path byte-for-byte identical. The Vulkan implementation uses a persistently
 * mapped RenderPearl buffer plus command-encoder copies.</p>
 */
public interface VoxyStaging {
    int BASE_ALLOCATION_ALIGNMENT = Math.max(VoxyBackend.isVulkan() ? 256
        : me.cortex.voxy.client.core.gl.Capabilities.INSTANCE.ssboBindingAlignment, 16);

    static int alignUpAlloc(int value) {
        return ((value + BASE_ALLOCATION_ALIGNMENT - 1) / BASE_ALLOCATION_ALIGNMENT)
            * BASE_ALLOCATION_ALIGNMENT;
    }

    /** Reserves {@code size} bytes in the upload staging buffer; returns the relative offset. */
    long rawUploadAddress(int size);

    /** CPU address of the start of the mapped upload staging buffer. */
    long uploadBaseAddress();

    /** The GPU-side buffer backing the upload staging area (bindable as an SSBO). */
    VoxyBuffer uploadBuffer();

    /** Reserves space in staging for {@code size} bytes targeted at {@code targetOffset}, returns a writable CPU address. */
    long upload(VoxyBuffer target, long targetOffset, long size);

    /** Flushes pending uploads into their target buffers. */
    void commit();

    /** Per-frame recycling of completed upload staging regions. */
    void tick();

    /** Per-frame delivery of completed download callbacks. */
    void downloadTick();

    /** Reads back a region of {@code source}; the callback receives (cpuAddress, size). */
    void download(VoxyBuffer source, long offset, long size, LongBiConsumer consumer);

    /** Reads back the entire {@code source}; the callback receives (cpuAddress, size). */
    default void download(VoxyBuffer source, LongBiConsumer consumer) {
        download(source, 0, source.size(), consumer);
    }

    /** Forces all pending downloads to complete and releases staging regions. */
    void flushWaitClear();

    static VoxyStaging instance() {
        return Holder.INSTANCE;
    }

    final class Holder {
        private static final VoxyStaging INSTANCE = VoxyBackend.isVulkan()
            ? new PearlStaging()
            : new GlStaging();
    }
}
