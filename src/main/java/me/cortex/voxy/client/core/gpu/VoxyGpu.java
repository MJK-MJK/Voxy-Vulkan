package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import me.cortex.voxy.client.core.VoxyBackend;

import static org.lwjgl.opengl.GL43C.GL_ALL_BARRIER_BITS;
import static org.lwjgl.opengl.GL43C.glMemoryBarrier;

/**
 * Central access point for the GPU device and backend-neutral resources.
 *
 * <p>OpenGL keeps using the existing raw GL classes; Vulkan uses RenderPearl
 * resources. This lets the two paths coexist while higher rendering layers are
 * migrated incrementally.</p>
 */
public final class VoxyGpu {
    private static volatile GpuDevice device;

    private VoxyGpu() {}

    public static synchronized void initialize(GpuDevice gpuDevice) {
        device = gpuDevice;
        VoxyBackend.initialize(gpuDevice);
    }

    public static GpuDevice device() {
        if (device == null) {
            throw new IllegalStateException("VoxyGpu has not been initialized");
        }
        return device;
    }

    public static boolean isInitialized() {
        return device != null;
    }

    public static VulkanDevice vulkanDevice() {
        if (!VoxyBackend.isVulkan() || device == null) {
            throw new IllegalStateException("Vulkan backend is not active");
        }
        try {
            var field = device.getClass().getDeclaredField("backend");
            field.setAccessible(true);
            Object backend = field.get(device);
            if (backend instanceof VulkanDevice vulkanDevice) return vulkanDevice;
        } catch (ReflectiveOperationException ignored) {
            // Fall through to the explicit error below.
        }
        throw new IllegalStateException("Unable to access the RenderPearl Vulkan device");
    }

    public static VoxyBuffer createBuffer(long size, int glFlags, String label) {
        if (VoxyBackend.isVulkan()) {
            return new PearlBufferResource(size, glFlags, label);
        }
        return new GlBufferResource(size, glFlags, label);
    }

    public static VoxyBuffer createBuffer(long size, String label) {
        return createBuffer(size, 0, label);
    }

    public static VoxyTexture createTexture(int glFormat, int levels, int width, int height, String label) {
        if (VoxyBackend.isVulkan()) {
            return new PearlTextureResource(glFormat, levels, width, height, label);
        }
        return new GlTextureResource(glFormat, levels, width, height, label);
    }

    public static VoxyTexture createTexture(GpuFormat format, int levels, int width, int height, String label) {
        if (VoxyBackend.isVulkan()) {
            return new PearlTextureResource(format, levels, width, height, label);
        }
        throw new UnsupportedOperationException("GpuFormat textures are only available on the Vulkan backend");
    }

    public static VoxySampler createSampler(boolean linear, boolean repeat, int maxAnisotropy) {
        if (VoxyBackend.isVulkan()) {
            return new PearlSamplerResource(linear, repeat, maxAnisotropy);
        }
        return new GlSamplerResource(linear, repeat, maxAnisotropy);
    }

    public static VoxyFramebuffer createFramebuffer(String label) {
        if (VoxyBackend.isVulkan()) {
            return new PearlFramebufferResource(label);
        }
        return new GlFramebufferResource(label);
    }

    /**
     * Backend-neutral memory barrier. Vulkan compute pipelines insert their own
     * command-buffer barriers; OpenGL still needs the explicit driver flush.
     */
    public static void memoryBarrier() {
        if (!VoxyBackend.isVulkan()) {
            glMemoryBarrier(GL_ALL_BARRIER_BITS);
        }
    }
}
