package me.cortex.voxy.client.core;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import me.cortex.voxy.client.core.gpu.VoxyVk;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager;
import me.cortex.voxy.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import me.cortex.voxy.client.core.rendering.hierachical.NodeCleaner;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICSectionRenderer;
import me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport;
import me.cortex.voxy.client.core.util.GPUTiming;
import me.cortex.voxy.common.Logger;

import java.util.function.BooleanSupplier;

import static org.lwjgl.vulkan.VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

/**
 * Minimal frame pipeline for the Vulkan backend.
 *
 * <p>The GL pipelines depend on offscreen framebuffers, blits and Iris UBO
 * plumbing that do not exist in a RenderPearl pass. Vulkan instead performs the
 * traversal in Voxy's compute pipelines and draws directly into the pass that
 * Sodium/Iris opened. The OpenGL/Iris pipelines remain untouched.</p>
 */
public final class VulkanRenderPipeline extends AbstractRenderPipeline {
    VulkanRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager,
                         NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal,
                         BooleanSupplier frexSupplier) {
        super(properties, nodeManager, nodeCleaner, traversal, frexSupplier, false);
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

        VoxyTextureView sceneDepth = wrap(target.getDepthTextureView(), false);
        viewport.hiZBuffer.buildMipChain(sceneDepth, target.width, target.height);
        // HiZ levels were rendered by RenderPearl; the raw graphics pass samples
        // level 0 through a descriptor, so record the resulting layout.
        VoxyTextureView hiZFull = viewport.hiZBuffer.getHizTextureView();
        VoxyVk.setLayout(VoxyVk.image(hiZFull), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

        VoxyTextureView hiZLevel0 = wrap(
            VoxyGpu.device().createTextureView(hiZFull.pearl().texture(), 0, 1), true);
        try {
            GPUTiming.INSTANCE.marker("RO");
            this.runDynamicWork(viewport);
            GPUTiming.INSTANCE.marker();

            renderer.renderVulkan((MDICViewport) viewport, pass, target, hiZLevel0);
        } finally {
            hiZLevel0.close();
        }
    }

    @Override
    public void free() {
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

    private static VoxyTextureView wrap(GpuTextureView view, boolean owned) {
        GpuFormat format = view.texture().getFormat();
        int width = view.getWidth(0);
        int height = view.getHeight(0);
        return new VoxyTextureView() {
            @Override
            public int width() { return width; }

            @Override
            public int height() { return height; }

            @Override
            public GpuFormat format() { return format; }

            @Override
            public GpuTextureView pearl() { return view; }

            @Override
            public void close() {
                if (owned && !view.isClosed()) view.close();
            }
        };
    }
}
