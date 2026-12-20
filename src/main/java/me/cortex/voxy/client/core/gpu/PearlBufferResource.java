package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

final class PearlBufferResource implements VoxyBuffer {
    private static final int FILL_CHUNK = 1 << 20;

    private final GpuBuffer buffer;

    PearlBufferResource(long size, int glFlags, String label) {
        // RenderPearl's public usage flags cannot request STORAGE_BUFFER, which
        // every Voxy SSBO needs. Allocate directly from the Vulkan backend while
        // keeping the GpuBuffer/VulkanGpuBuffer contract used by its encoders.
        this.buffer = RawVulkanBuffer.create(VoxyGpu.vulkanDevice(), label, size);
    }

    @Override
    public long size() {
        return this.buffer.size();
    }

    @Override
    public boolean isClosed() {
        return this.buffer.isClosed();
    }

    @Override
    public GpuBuffer pearl() {
        return this.buffer;
    }

    @Override
    public void upload(ByteBuffer data, long offset) {
        ByteBuffer src = data.duplicate();
        int length = src.remaining();
        if (length == 0) return;
        // RenderPearl's shared encoder rejects buffer writes while Sodium/Iris
        // keep their render pass open. Raw Vulkan transfers do not.
        RawVulkanCommands.writeBuffer((VulkanGpuBuffer) this.buffer, offset, src);
    }

    @Override
    public void zero() {
        this.fill(0);
    }

    @Override
    public void zeroRange(long offset, long size) {
        long remaining = size;
        long cursor = offset;
        while (remaining > 0) {
            int length = (int) Math.min(remaining, FILL_CHUNK);
            ByteBuffer zeros = MemoryUtil.memAlloc(length);
            try {
                zeros.clear().limit(length);
                this.upload(zeros, cursor);
            } finally {
                MemoryUtil.memFree(zeros);
            }
            cursor += length;
            remaining -= length;
        }
    }

    @Override
    public void fill(int value) {
        ByteBuffer chunk = MemoryUtil.memAlloc(FILL_CHUNK);
        try {
            long offset = 0;
            long remaining = this.buffer.size();
            while (remaining > 0) {
                int length = (int) Math.min(remaining, FILL_CHUNK);
                chunk.clear();
                for (int i = 0; i + 4 <= length; i += 4) {
                    chunk.putInt(value);
                }
                while (chunk.position() < length) {
                    chunk.put((byte) 0);
                }
                chunk.flip().limit(length);
                this.upload(chunk, offset);
                offset += length;
                remaining -= length;
            }
        } finally {
            MemoryUtil.memFree(chunk);
        }
    }

    @Override
    public void close() {
        if (!this.buffer.isClosed()) this.buffer.close();
    }
}
