package me.cortex.voxy.client.core.gpu;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.system.MemoryStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.vulkan.VK13.*;

/** Small helpers shared by Voxy's raw Vulkan passes. */
public final class VoxyVk {
    private static final Map<Long, Integer> IMAGE_LAYOUTS = new ConcurrentHashMap<>();

    private VoxyVk() {}

    public static int layout(long image) {
        return IMAGE_LAYOUTS.getOrDefault(image, VK_IMAGE_LAYOUT_UNDEFINED);
    }

    public static void setLayout(long image, int layout) {
        IMAGE_LAYOUTS.put(image, layout);
    }

    /** Records an image layout transition on {@code commandBuffer}. */
    public static void transition(VkCommandBuffer commandBuffer, MemoryStack stack, long image,
                                  int oldLayout, int newLayout, int aspectMask) {
        if (image == VK_NULL_HANDLE || oldLayout == newLayout) return;
        var barriers = VkImageMemoryBarrier.calloc(1, stack);
        barriers.sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
            .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
            .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT)
            .oldLayout(oldLayout)
            .newLayout(newLayout)
            .image(image);
        barriers.subresourceRange()
            .aspectMask(aspectMask)
            .baseMipLevel(0)
            .levelCount(VK_REMAINING_MIP_LEVELS)
            .baseArrayLayer(0)
            .layerCount(VK_REMAINING_ARRAY_LAYERS);
        vkCmdPipelineBarrier(commandBuffer,
            VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
            0, null, null, barriers);
        setLayout(image, newLayout);
    }
}
