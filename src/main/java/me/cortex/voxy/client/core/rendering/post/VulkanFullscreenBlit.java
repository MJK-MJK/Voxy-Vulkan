package me.cortex.voxy.client.core.rendering.post;

import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import me.cortex.voxy.client.core.gpu.VoxyGraphicsPipeline;
import me.cortex.voxy.client.core.gpu.VoxyRenderPass;
import net.minecraft.resources.Identifier;

import java.util.List;
import java.util.function.Consumer;

/**
 * Vulkan equivalent of {@link FullscreenBlit}, built on RenderPearl's
 * graphics-pipeline API so it can draw into Minecraft/Iris render passes.
 */
public final class VulkanFullscreenBlit implements AutoCloseable {
    private final VoxyGraphicsPipeline pipeline;
    private final int vertexCount;

    public VulkanFullscreenBlit(String label, Identifier vertexShader, Identifier fragmentShader,
                                List<BindGroupLayout> bindGroupLayouts, int pushConstantSize) {
        this(label, vertexShader, fragmentShader, bindGroupLayouts, pushConstantSize,
            List.of(), new ColorTargetState[]{ColorTargetState.DEFAULT}, DepthStencilState.DEFAULT,
            PrimitiveTopology.TRIANGLES, 3, List.of());
    }

    public VulkanFullscreenBlit(String label, Identifier vertexShader, Identifier fragmentShader,
                                List<BindGroupLayout> bindGroupLayouts, int pushConstantSize,
                                List<VertexFormat> vertexFormats, ColorTargetState[] colorTargets,
                                DepthStencilState depthStencil, PrimitiveTopology topology,
                                int vertexCount, List<String> defines) {
        this.vertexCount = vertexCount;
        this.pipeline = VoxyGraphicsPipeline.compile(
            Identifier.parse("voxy:vulkan/post/" + label),
            vertexShader,
            fragmentShader,
            pushConstantSize,
            bindGroupLayouts,
            vertexFormats,
            colorTargets,
            depthStencil,
            PolygonMode.FILL,
            false,
            topology,
            defines
        );
    }

    /**
     * Draws a fullscreen triangle. {@code setup} is responsible for binding
     * textures, samplers, buffers and push constants expected by the shader.
     */
    public void draw(VoxyRenderPass pass, Consumer<VoxyGraphicsPipeline> setup) {
        this.pipeline.bind(pass);
        if (setup != null) setup.accept(this.pipeline);
        this.pipeline.draw(pass, this.vertexCount, 1, 0, 0);
    }

    @Override
    public void close() {
        this.pipeline.close();
    }
}
