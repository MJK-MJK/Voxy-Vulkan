package me.cortex.voxy.client.core;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxyTexture;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager;
import me.cortex.voxy.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import me.cortex.voxy.client.core.rendering.hierachical.NodeCleaner;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICSectionRenderer;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport;
import me.cortex.voxy.client.core.util.GPUTiming;
import me.cortex.voxy.common.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/**
 * Minimal frame pipeline for the Vulkan backend.
 *
 * <p>The GL pipelines depend on offscreen framebuffers, blits and Iris UBO
 * plumbing that do not exist in a RenderPearl pass. Vulkan instead performs the
 * traversal in Voxy's compute pipelines and draws directly into the pass that
 * Sodium/Iris opened. The OpenGL/Iris pipelines remain untouched.</p>
 *
 * <p>RenderPearl exposes a single shared command encoder. Sodium/Iris keep the
 * render pass open while Voxy is invoked, so no encoder command
 * ({@code createRenderPass}, {@code writeToTexture}, ...) is legal at that
 * point. A real HiZ pyramid therefore cannot be built inside the pass. Instead,
 * two constant-depth placeholders are created once at construction time (which
 * runs while the world is loading, outside any pass):</p>
 * <ul>
 *   <li>HiZ placeholder = FAR: occlusion culling degrades to "everything
 *       visible" (no node is ever culled by depth).</li>
 *   <li>depth placeholder = NEAR: the terrain fragment depth-discard becomes a
 *       no-op; the hardware depth test still guarantees correct composition
 *       with the vanilla terrain already in the depth attachment.</li>
 * </ul>
 */
public final class VulkanRenderPipeline extends AbstractRenderPipeline {
    private final VoxyTexture vkHizPlaceholder;
    private final VoxyTextureView vkHizPlaceholderView;
    private final VoxyTexture vkDepthPlaceholder;
    private final VoxyTextureView vkDepthPlaceholderView;

    VulkanRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager,
                         NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal,
                         BooleanSupplier frexSupplier) {
        super(properties, nodeManager, nodeCleaner, traversal, frexSupplier, false);
        this.vkHizPlaceholder = createDepthPlaceholder(properties.clearDepth(), "Voxy HiZ placeholder");
        this.vkHizPlaceholderView = this.vkHizPlaceholder.createView();
        this.vkDepthPlaceholder = createDepthPlaceholder(properties.inverseClearDepth(), "Voxy depth placeholder");
        this.vkDepthPlaceholderView = this.vkDepthPlaceholder.createView();
    }

    /** Creates a 1x1 R32F texture filled with a single constant depth value. */
    private static VoxyTexture createDepthPlaceholder(float value, String label) {
        VoxyTexture texture = VoxyGpu.createTexture(GpuFormat.R32_FLOAT, 1, 1, 1, label);
        ByteBuffer data = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        data.putFloat(value).flip();
        texture.upload(0, data);
        return texture;
    }

    @Override
    public void runPipeline(Viewport<?> viewport, int sourceDepthTexture, int sourceColourTexture,
                            int srcWidth, int srcHeight) {
        // The GL driver is intentionally unused on Vulkan. VoxyRenderSystem calls
        // runPipelineVulkan with the active RenderPearl pass instead.
    }

    @Override
    public void runPipelineVulkan(Viewport<?> viewport, RenderPass pass, RenderTarget target) {
        if (!(this.sectionRenderer instanceof MDICSectionRenderer renderer)) {
            throw new IllegalStateException("Vulkan LoD requires the MDIC section renderer");
        }
        if (!target.hasDepth()) {
            Logger.error("Voxy Vulkan LoD needs a depth attachment on the active render target");
            return;
        }

        // Point traversal at the FAR placeholder before runDynamicWork binds it.
        viewport.hiZBuffer.setVulkanPlaceholder(this.vkHizPlaceholderView);

        GPUTiming.INSTANCE.marker("RO");
        this.runDynamicWork(viewport);
        GPUTiming.INSTANCE.marker();

        // The NEAR placeholder disables per-fragment occlusion discard; the
        // hardware depth test keeps Voxy terrain behind the vanilla terrain.
        renderer.renderVulkan((MDICViewport) viewport, pass, target, this.vkDepthPlaceholderView);
    }

    @Override
    public void free() {
        this.vkHizPlaceholderView.close();
        this.vkHizPlaceholder.close();
        this.vkDepthPlaceholderView.close();
        this.vkDepthPlaceholder.close();
        super.free0();
    }

    @Override
    protected int setup(Viewport<?> viewport, int sourceDepthTexture, int srcWidth, int srcHeight) {
        return 0;
    }

    @Override
    protected void postOpaquePreTranslucent(Viewport<?> viewport, int sourceDepthTexture) {
    }

    @Override
    public void setupAndBindOpaque(Viewport<?> viewport) {
    }

    @Override
    public void setupAndBindTranslucent(Viewport<?> viewport) {
    }
}
