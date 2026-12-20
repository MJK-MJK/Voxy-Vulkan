package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_SRC;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_HINT_CLIENT_STORAGE;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_READ;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_WRITE;

/**
 * Vulkan staging implementation of the upload/download streams.
 *
 * <p>A persistently mapped CPU-visible buffer accepts writes; on commit the
 * pending ranges are copied into their GPU targets and released once the GPU
 * fence signals. Downloads copy GPU ranges into a mapped readback buffer and
 * dispatch the callback once the copy has completed.</p>
 */
final class PearlStaging implements VoxyStaging {
    private static final int UPLOAD_SIZE = 1 << 26;   // 64 MB
    private static final int DOWNLOAD_SIZE = 1 << 25; // 32 MB

    private final GpuBuffer uploadBuffer;
    private final VoxyBuffer uploadView;
    private final GpuBuffer downloadBuffer;
    private final ByteBuffer uploadMapped;
    private final ByteBuffer downloadMapped;

    private long uploadCursor = 0;
    private long downloadCursor = 0;
    private final List<Copy> pending = new ArrayList<>();
    private final Deque<Batch> inFlight = new ArrayDeque<>();

    PearlStaging() {
        int uploadUsage = USAGE_COPY_SRC | USAGE_MAP_WRITE | USAGE_HINT_CLIENT_STORAGE;
        int downloadUsage = USAGE_COPY_DST | USAGE_MAP_READ | USAGE_HINT_CLIENT_STORAGE;
        this.uploadBuffer = VoxyGpu.device().createBuffer(() -> "Voxy upload staging", uploadUsage, UPLOAD_SIZE);
        this.downloadBuffer = VoxyGpu.device().createBuffer(() -> "Voxy download staging", downloadUsage, DOWNLOAD_SIZE);
        this.uploadMapped = this.uploadBuffer.map(0, UPLOAD_SIZE, false, true).data();
        this.downloadMapped = this.downloadBuffer.map(0, DOWNLOAD_SIZE, true, false).data();
        this.uploadView = new UploadView();
    }

    @Override
    public long rawUploadAddress(int size) {
        long offset = alignUp(this.uploadCursor, 16);
        this.uploadCursor = offset + size;
        if (this.uploadCursor > UPLOAD_SIZE) {
            throw new IllegalStateException("Voxy upload staging overflow");
        }
        return offset;
    }

    @Override
    public long uploadBaseAddress() {
        return MemoryUtil.memAddress(this.uploadMapped);
    }

    @Override
    public VoxyBuffer uploadBuffer() {
        return this.uploadView;
    }

    @Override
    public long upload(VoxyBuffer target, long targetOffset, long size) {
        long offset = rawUploadAddress((int) size);
        this.pending.add(new Copy(offset, target.pearl(), targetOffset, size));
        return uploadBaseAddress() + offset;
    }

    @Override
    public void commit() {
        if (this.pending.isEmpty()) return;
        CommandEncoder encoder = VoxyGpu.device().createCommandEncoder();
        for (Copy copy : this.pending) {
            GpuBufferSlice src = this.uploadBuffer.slice(copy.srcOffset, copy.size);
            GpuBufferSlice dst = copy.target.slice(copy.dstOffset, copy.size);
            // RenderPearl expects (source, destination).
            encoder.copyToBuffer(src, dst);
        }
        GpuFence fence = encoder.createFence();
        encoder.submit();
        this.inFlight.add(new Batch(fence, new ArrayList<>(this.pending)));
        this.pending.clear();
        this.uploadCursor = 0;
    }

    @Override
    public void tick() {
        while (!this.inFlight.isEmpty() && this.inFlight.peek().fence.awaitCompletion(0)) {
            this.inFlight.pop();
        }
    }

    @Override
    public void downloadTick() {
        // Vulkan downloads complete synchronously inside download().
    }

    @Override
    public void download(VoxyBuffer source, long offset, long size, LongBiConsumer consumer) {
        long slot = alignUp(this.downloadCursor, 16);
        this.downloadCursor = slot + size;
        if (this.downloadCursor > DOWNLOAD_SIZE) {
            throw new IllegalStateException("Voxy download staging overflow");
        }
        CommandEncoder encoder = VoxyGpu.device().createCommandEncoder();
        encoder.copyToBuffer(source.pearl().slice(offset, size), this.downloadBuffer.slice(slot, size));
        GpuFence fence = encoder.createFence();
        encoder.submit();
        fence.awaitCompletion(GpuFence.NO_TIMEOUT);
        consumer.accept(MemoryUtil.memAddress(this.downloadMapped) + slot, size);
        this.downloadCursor = 0;
    }

    @Override
    public void flushWaitClear() {
        while (!this.inFlight.isEmpty()) {
            Batch batch = this.inFlight.pop();
            batch.fence.awaitCompletion(GpuFence.NO_TIMEOUT);
            batch.fence.close();
        }
        this.downloadCursor = 0;
    }

    private static long alignUp(long value, long alignment) {
        return ((value + alignment - 1) / alignment) * alignment;
    }

    private record Copy(long srcOffset, GpuBuffer target, long dstOffset, long size) {}
    private record Batch(GpuFence fence, List<Copy> copies) {}

    private final class UploadView implements VoxyBuffer {
        @Override public long size() { return UPLOAD_SIZE; }
        @Override public boolean isClosed() { return uploadBuffer.isClosed(); }
        @Override public GpuBuffer pearl() { return uploadBuffer; }
        @Override public void upload(ByteBuffer data, long offset) {
            ByteBuffer dst = uploadMapped.duplicate();
            dst.position((int) offset);
            dst.put(data.duplicate());
        }
        @Override public void zero() { /* staging scratch */ }
        @Override public void zeroRange(long offset, long size) { /* staging scratch */ }
        @Override public void fill(int value) { /* staging scratch */ }
        @Override public void close() { /* owned by staging */ }
    }
}
