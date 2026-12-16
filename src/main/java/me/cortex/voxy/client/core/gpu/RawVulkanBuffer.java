package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_SRC;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDIRECT_PARAMETERS;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDEX;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_VERTEX;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Vulkan buffer allocated with the RenderPearl VMA allocator but with the raw
 * Vulkan usage bits Voxy needs.
 *
 * <p>RenderPearl's public usage flags cannot express
 * {@code VK_BUFFER_USAGE_STORAGE_BUFFER_BIT}, yet Voxy binds all of its buffers
 * as SSBOs. This class still implements {@link VulkanGpuBuffer}, so RenderPearl
 * command encoders can copy into it and Voxy's raw pipelines can bind it.</p>
 */
final class RawVulkanBuffer extends VulkanGpuBuffer {
    private static final int VOKY_USAGE =
        VK_BUFFER_USAGE_TRANSFER_SRC_BIT
        | VK_BUFFER_USAGE_TRANSFER_DST_BIT
        | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
        | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
        | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
        | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
        | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;

    /**
     * RenderPearl validates copies and binds against its own usage bitmask,
     * not the raw Vulkan bits used to allocate the buffer. In particular
     * {@code USAGE_COPY_DST} (8) is not implied by
     * {@code VK_BUFFER_USAGE_TRANSFER_DST_BIT} (2), so report the API-level
     * capabilities explicitly while keeping the wider Vk allocation above.
     */
    private static final int PEARL_USAGE =
        USAGE_COPY_SRC | USAGE_COPY_DST
        | USAGE_VERTEX | USAGE_INDEX | USAGE_UNIFORM
        | USAGE_INDIRECT_PARAMETERS;

    private final VulkanDevice device;
    private final long vmaAllocation;
    private boolean closed;

    private RawVulkanBuffer(VulkanDevice device, String label, long size, Allocation allocation) {
        super(allocation.buffer(), PEARL_USAGE, size);
        this.device = device;
        this.vmaAllocation = allocation.allocation();
    }

    static RawVulkanBuffer create(VulkanDevice device, String label, long size) {
        Allocation allocation = allocate(device, label, size);
        return new RawVulkanBuffer(device, label, size, allocation);
    }

    private static Allocation allocate(VulkanDevice device, String label, long size) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                .sType$Default()
                .size(size)
                .usage(VOKY_USAGE)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack)
                .usage(org.lwjgl.util.vma.Vma.VMA_MEMORY_USAGE_AUTO);
            var buffer = stack.callocLong(1);
            var allocation = stack.callocPointer(1);
            int result = Vma.vmaCreateBuffer(device.vma(), info, allocInfo, buffer, allocation, null);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vmaCreateBuffer failed for " + label + ": " + result);
            }
            return new Allocation(buffer.get(0), allocation.get(0));
        }
    }

    @Override
    public boolean isClosed() {
        return this.closed;
    }

    @Override
    public void close() {
        if (this.closed) return;
        this.closed = true;
        Vma.vmaDestroyBuffer(this.device.vma(), this.vkBuffer(), this.vmaAllocation);
    }

    @Override
    public void destroy() {
        close();
    }

    @Override
    public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var pointer = stack.callocPointer(1);
            int result = Vma.vmaMapMemory(this.device.vma(), this.vmaAllocation, pointer);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vmaMapMemory failed: " + result);
            }
            ByteBuffer data = MemoryUtil.memByteBuffer(pointer.get(0), (int) length);
            data.order(ByteOrder.nativeOrder());
            return new GpuBufferSlice.MappedView(slice(offset, length), data,
                () -> Vma.vmaUnmapMemory(this.device.vma(), this.vmaAllocation));
        }
    }

    private record Allocation(long buffer, long allocation) {}
}
