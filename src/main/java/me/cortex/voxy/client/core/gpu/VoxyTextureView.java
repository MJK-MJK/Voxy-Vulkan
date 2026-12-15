package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;

/**
 * Backend-neutral texture view resource.
 */
public interface VoxyTextureView extends AutoCloseable {
    default int width() {
        throw new UnsupportedOperationException("Texture view width is unavailable");
    }

    default int height() {
        throw new UnsupportedOperationException("Texture view height is unavailable");
    }

    default GpuFormat format() {
        throw new UnsupportedOperationException("Texture view format is unavailable");
    }

    default GpuTextureView pearl() {
        throw new UnsupportedOperationException("This texture view is not backed by RenderPearl");
    }

    default int glId() {
        throw new UnsupportedOperationException("This texture view is not backed by OpenGL");
    }

    /** Raw Vulkan image view handle, used by the low-level Voxy graphics path. */
    default long vkImageView() {
        GpuTextureView view = pearl();
        if (view instanceof VulkanGpuTextureView vkView) return vkView.vkImageView();
        throw new UnsupportedOperationException("This texture view is not backed by Vulkan");
    }

    /** Raw Vulkan image handle backing this view. */
    default long vkImage() {
        GpuTextureView view = pearl();
        if (view instanceof VulkanGpuTextureView vkView && vkView.texture() instanceof VulkanGpuTexture vkTexture) {
            return vkTexture.vkImage();
        }
        throw new UnsupportedOperationException("This texture view is not backed by Vulkan");
    }

    @Override
    void close();
}
