package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.system.MemoryStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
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

    /** Returns the command buffer RenderPearl is recording this pass into. */
    public static VkCommandBuffer commandBuffer(RenderPass pass) {
        try {
            Object backend = getFieldValue(pass, "backend");
            // With Iris shader packs active the RenderPearl pass is wrapped in one
            // or more ForwardingRenderPass backends that themselves expose no
            // command buffer; unwrap through their "delegate" fields.
            for (int i = 0; i < 8 && backend != null; i++) {
                try {
                    Field commandBufferField = findField(backend.getClass(), "commandBuffer");
                    commandBufferField.setAccessible(true);
                    return (VkCommandBuffer) commandBufferField.get(backend);
                } catch (NoSuchFieldException e) {
                    Field delegateField = findField(backend.getClass(), "delegate");
                    delegateField.setAccessible(true);
                    backend = delegateField.get(backend);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to access RenderPearl Vulkan command buffer", e);
        }
        throw new IllegalStateException("Unable to access RenderPearl Vulkan command buffer");
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object getFieldValue(Object target, String name) throws ReflectiveOperationException {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    /**
     * Returns every colour attachment of the pass, in order. Unused
     * attachments are represented by {@code null} so dynamic-rendering
     * pipelines can keep the same attachment indices as Iris shader packs.
     */
    public static List<GpuFormat> colorFormats(RenderPass pass) {
        try {
            Field field = com.mojang.renderpearl.frontend.FrontendRenderPass.class
                .getDeclaredField("colorAttachments");
            field.setAccessible(true);
            List<?> attachments = (List<?>) field.get(pass);
            List<GpuFormat> formats = new ArrayList<>(attachments.size());
            for (Object attachment : attachments) {
                if (attachment == null) {
                    formats.add(null);
                    continue;
                }
                Method textureView = attachment.getClass().getMethod("textureView");
                textureView.setAccessible(true);
                Object view = textureView.invoke(attachment);
                formats.add(view == null ? null : ((GpuTextureView) view).texture().getFormat());
            }
            return formats;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to read RenderPearl colour attachments", e);
        }
    }

    public static VulkanDevice device() {
        return VoxyGpu.vulkanDevice();
    }

    public static long buffer(VoxyBuffer buffer) {
        return ((VulkanGpuBuffer) buffer.pearl()).vkBuffer();
    }

    public static long imageView(VoxyTextureView view) {
        return ((VulkanGpuTextureView) view.pearl()).vkImageView();
    }

    public static long image(VoxyTextureView view) {
        return ((VulkanGpuTextureView) view.pearl()).texture().vkImage();
    }

    public static long sampler(VoxySampler sampler) {
        return ((VulkanGpuSampler) sampler.pearl()).vkSampler();
    }

    public static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan error " + result);
        }
    }

    /** Full execution/memory barrier on the shared graphics command buffer. */
    public static void fullBarrier(VkCommandBuffer commandBuffer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier.calloc(1, stack)
                .sType$Default()
                .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
            vkCmdPipelineBarrier(commandBuffer,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0, barrier, null, null);
        }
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
