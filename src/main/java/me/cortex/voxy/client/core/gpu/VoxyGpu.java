package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import me.cortex.voxy.client.core.VoxyBackend;

import java.nio.ByteBuffer;

import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_HINT_CLIENT_STORAGE;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_READ;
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
     * Reads back a mip level of a RenderPearl texture into a packed RGBA int
     * array, synchronously. Used by the software model baker to sample the
     * block atlas on the Vulkan backend where raw GL reads are illegal.
     *
     * @param texture the source texture (must have {@code USAGE_COPY_SRC})
     * @param level   the mip level to read
     * @param width   the mip width
     * @param height  the mip height
     * @return packed RGBA pixels in row-major order
     */
    public static int[] readTexture(GpuTexture texture, int level, int width, int height) {
        int blockSize = texture.getFormat().blockSize();
        long bytes = (long) width * height * blockSize;
        int usage = USAGE_COPY_DST | USAGE_MAP_READ | USAGE_HINT_CLIENT_STORAGE;
        GpuBuffer buffer = device().createBuffer(() -> "Voxy texture readback", usage, bytes);
        try {
            CommandEncoder encoder = device().createCommandEncoder();
            // 5-arg overload copies the whole mip level: x=0,y=0,w,h from the
            // texture's own dimensions; the Runnable is a destroy callback.
            encoder.copyTextureToBuffer(texture, buffer, 0L, () -> {}, level);
            GpuFence fence = encoder.createFence();
            encoder.submit();
            fence.awaitCompletion(GpuFence.NO_TIMEOUT);
            fence.close();

            // MappedView.close() triggers the unmap (via its onClose action).
            // RenderPearl refuses to close a buffer while it still has an
            // active mapping, so the view must be closed before the buffer.
            try (var mapped = buffer.map(0, bytes, true, false)) {
                ByteBuffer data = mapped.data();
                int[] pixels = new int[width * height];
                data.asIntBuffer().get(pixels);
                return pixels;
            }
        } finally {
            buffer.close();
        }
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
