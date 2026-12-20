package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.ByteBuffer;

import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_SRC;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_HINT_CLIENT_STORAGE;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_WRITE;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Raw Vulkan transfer commands for Voxy's staging traffic.
 *
 * <p>RenderPearl exposes a single shared {@code FrontendCommandEncoder}. While
 * Sodium/Iris have a render pass open, that encoder rejects every command that
 * is not a draw ({@code writeToBuffer}, {@code copyToBuffer},
 * {@code copyTextureToBuffer}, ...). Voxy's dynamic traversal runs from inside
 * that pass, so its counter clears and staging uploads must bypass the frontend
 * encoder entirely. The compute pipelines already submit raw Vulkan command
 * buffers on the same queue; this class follows the same pattern.</p>
 */
final class RawVulkanCommands {
    private static final int STAGING_SIZE = 1 << 25; // 32 MB, enough for one FILL_CHUNK

    private static VulkanDevice device;
    private static org.lwjgl.vulkan.VkDevice vk;
    private static org.lwjgl.vulkan.VkQueue queue;
    private static long commandPool;
    private static long fence;
    private static VkCommandBuffer commandBuffer;
    private static VulkanGpuBuffer stagingBuffer;
    private static GpuBufferSlice.MappedView stagingMapping;
    private static ByteBuffer stagingMapped;

    private RawVulkanCommands() {}

    private static synchronized void initialize() {
        if (device != null) return;
        device = VoxyGpu.vulkanDevice();
        vk = device.vkDevice();
        var graphicsQueue = device.graphicsQueue();
        queue = graphicsQueue.vkQueue();
        int family = graphicsQueue.queueFamilyIndex();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var poolInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType$Default()
                .commandPool(commandPool = createCommandPool(stack, family))
                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandBufferCount(1);
            var buffers = stack.mallocPointer(1);
            VoxyVk.check(vkAllocateCommandBuffers(vk, poolInfo, buffers), "vkAllocateCommandBuffers");
            commandBuffer = new VkCommandBuffer(buffers.get(0), vk);

            long fenceHandle = createFence(stack);
            fence = fenceHandle;

            stagingBuffer = (VulkanGpuBuffer) VoxyGpu.device().createBuffer(
                () -> "Voxy raw transfer staging",
                USAGE_COPY_SRC | USAGE_MAP_WRITE | USAGE_HINT_CLIENT_STORAGE,
                STAGING_SIZE);
            stagingMapping = stagingBuffer.map(0, STAGING_SIZE, false, true);
            stagingMapped = stagingMapping.data();
        }
    }

    private static long createCommandPool(MemoryStack stack, int family) {
        var info = org.lwjgl.vulkan.VkCommandPoolCreateInfo.calloc(stack)
            .sType$Default()
            .queueFamilyIndex(family)
            .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
        var out = stack.mallocLong(1);
        VoxyVk.check(vkCreateCommandPool(vk, info, null, out), "vkCreateCommandPool");
        return out.get(0);
    }

    private static long createFence(MemoryStack stack) {
        var info = VkFenceCreateInfo.calloc(stack).sType$Default();
        var out = stack.mallocLong(1);
        VoxyVk.check(vkCreateFence(vk, info, null, out), "vkCreateFence");
        return out.get(0);
    }

    /** Copies host data into a Voxy buffer without touching the shared encoder. */
    static synchronized void writeBuffer(VulkanGpuBuffer target, long targetOffset, ByteBuffer data) {
        int size = data.remaining();
        if (size == 0) return;
        initialize();
        if (size > STAGING_SIZE) {
            throw new IllegalArgumentException("Voxy raw upload too large: " + size);
        }
        long src = MemoryUtil.memAddress(data);
        long dst = MemoryUtil.memAddress(stagingMapped);
        MemoryUtil.memCopy(src, dst, size);
        copyBufferRaw(stagingBuffer.vkBuffer(), 0, target.vkBuffer(), targetOffset, size);
    }

    /** Copies one GPU buffer to another without touching the shared encoder. */
    static synchronized void copyBuffer(VulkanGpuBuffer source, long sourceOffset,
                                        VulkanGpuBuffer target, long targetOffset, long size) {
        if (size == 0) return;
        initialize();
        copyBufferRaw(source.vkBuffer(), sourceOffset, target.vkBuffer(), targetOffset, size);
    }

    /** Uploads host data into a texture level without touching the shared encoder. */
    static synchronized void writeTexture(VulkanGpuTexture texture, int level, int x, int y,
                                          int width, int height, ByteBuffer data) {
        initialize();
        int size = data.remaining();
        if (size == 0) return;
        if (size > STAGING_SIZE) {
            throw new IllegalArgumentException("Voxy raw texture upload too large: " + size);
        }
        MemoryUtil.memCopy(MemoryUtil.memAddress(data), MemoryUtil.memAddress(stagingMapped), size);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            begin(stack);
            var region = VkBufferImageCopy.calloc(1, stack)
                .bufferOffset(0)
                .bufferRowLength(width)
                .bufferImageHeight(height);
            region.imageSubresource()
                .aspectMask(aspectMask(texture.getFormat()))
                .mipLevel(level)
                .baseArrayLayer(0)
                .layerCount(1);
            region.imageOffset().set(x, y, 0);
            region.imageExtent().set(width, height, 1);
            vkCmdCopyBufferToImage(commandBuffer, stagingBuffer.vkBuffer(), texture.vkImage(),
                VK_IMAGE_LAYOUT_GENERAL, region);
            submitAndWait(stack);
        }
    }

    /**
     * Reads a texture level into a readback buffer. RenderPearl itself uses the
     * GENERAL layout for image-to-buffer copies, so we do the same here.
     */
    static synchronized void copyTextureToBuffer(VulkanGpuTexture texture, GpuFormat format, int level,
                                                  int width, int height,
                                                  VulkanGpuBuffer target, long targetOffset) {
        initialize();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            begin(stack);
            var region = VkBufferImageCopy.calloc(1, stack)
                .bufferOffset(targetOffset)
                .bufferRowLength(width)
                .bufferImageHeight(height);
            region.imageSubresource()
                .aspectMask(aspectMask(format))
                .mipLevel(level)
                .baseArrayLayer(0)
                .layerCount(1);
            region.imageOffset().set(0, 0, 0);
            region.imageExtent().set(width, height, 1);
            vkCmdCopyImageToBuffer(commandBuffer, texture.vkImage(), VK_IMAGE_LAYOUT_GENERAL,
                target.vkBuffer(), region);
            submitAndWait(stack);
        }
    }

    private static int aspectMask(GpuFormat format) {
        return switch (format) {
            case D32_FLOAT, D24_UNORM_S8_UINT, D32_FLOAT_S8_UINT -> VK_IMAGE_ASPECT_DEPTH_BIT;
            default -> VK_IMAGE_ASPECT_COLOR_BIT;
        };
    }

    private static void copyBufferRaw(long source, long sourceOffset,
                                      long target, long targetOffset, long size) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            begin(stack);
            var region = VkBufferCopy.calloc(1, stack)
                .srcOffset(sourceOffset)
                .dstOffset(targetOffset)
                .size(size);
            vkCmdCopyBuffer(commandBuffer, source, target, region);
            submitAndWait(stack);
        }
    }

    private static void begin(MemoryStack stack) {
        VoxyVk.check(vkResetCommandBuffer(commandBuffer, 0), "vkResetCommandBuffer");
        var beginInfo = VkCommandBufferBeginInfo.calloc(stack)
            .sType$Default()
            .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
        VoxyVk.check(vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");
        // Make host writes to the staging buffer visible to the transfer.
        VoxyVk.fullBarrier(commandBuffer);
    }

    private static void submitAndWait(MemoryStack stack) {
        VoxyVk.fullBarrier(commandBuffer);
        VoxyVk.check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");
        var submitInfo = VkSubmitInfo.calloc(stack)
            .sType$Default()
            .pCommandBuffers(stack.pointers(commandBuffer));
        VoxyVk.check(vkResetFences(vk, stack.longs(fence)), "vkResetFences");
        VoxyVk.check(vkQueueSubmit(queue, submitInfo, fence), "vkQueueSubmit");
        VoxyVk.check(vkWaitForFences(vk, stack.longs(fence), true, Long.MAX_VALUE), "vkWaitForFences");
    }
}
