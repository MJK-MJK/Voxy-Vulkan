package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import me.cortex.voxy.client.core.VoxyBackend;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;

/**
 * Backend-neutral graphics pipeline facade.
 *
 * <p>The Vulkan implementation delegates to RenderPearl so draw commands can
 * participate in the same render pass and synchronization scope as Minecraft
 * and Iris. OpenGL call sites are unchanged and continue to use GLSL programs.</p>
 */
public interface VoxyGraphicsPipeline extends AutoCloseable {
    CompiledRenderPipeline pearl();

    default void bind(RenderPass pass) {
        pass.setPipeline(pearl());
    }

    default void bind(VoxyRenderPass pass) {
        bind(pass.pearl());
    }

    default void setUniform(RenderPass pass, String name, GpuTextureView view, GpuSampler sampler) {
        pass.setUniform(name, view, sampler);
    }

    default void setUniform(RenderPass pass, String name, VoxyBuffer buffer) {
        pass.setUniform(name, buffer.pearl());
    }

    default void setUniform(RenderPass pass, String name, GpuBufferSlice slice) {
        pass.setUniform(name, slice);
    }

    default void pushConstants(RenderPass pass, ByteBuffer data) {
        pass.pushConstants(data);
    }

    default void pushConstants(VoxyRenderPass pass, ByteBuffer data) {
        pushConstants(pass.pearl(), data);
    }

    default void draw(RenderPass pass, int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        pass.draw(vertexCount, instanceCount, firstVertex, firstInstance);
    }

    default void draw(VoxyRenderPass pass, int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        draw(pass.pearl(), vertexCount, instanceCount, firstVertex, firstInstance);
    }

    default void drawIndexed(RenderPass pass, int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        pass.drawIndexed(indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    default void drawIndexed(VoxyRenderPass pass, int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        drawIndexed(pass.pearl(), indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    default void drawIndexedIndirect(RenderPass pass, VoxyBuffer buffer, long offset) {
        pass.drawIndexedIndirect(new GpuBufferSlice(buffer.pearl(), offset, buffer.size() - offset), 0);
    }

    default void drawIndexedIndirect(VoxyRenderPass pass, VoxyBuffer buffer, long offset) {
        drawIndexedIndirect(pass.pearl(), buffer, offset);
    }

    @Override
    void close();

    /**
     * Compiles a RenderPearl graphics pipeline from Voxy's preprocessed Vulkan
     * GLSL resources.
     */
    static VoxyGraphicsPipeline compile(Identifier id, Identifier vertexShader, Identifier fragmentShader,
                                        int pushConstantSize, List<BindGroupLayout> bindGroupLayouts,
                                        List<VertexFormat> vertexFormats,
                                        ColorTargetState[] colorTargets,
                                        DepthStencilState depthStencil,
                                        PolygonMode polygonMode, boolean cull,
                                        PrimitiveTopology topology) {
        return compile(id, vertexShader, fragmentShader, pushConstantSize, bindGroupLayouts,
            vertexFormats, colorTargets, depthStencil, polygonMode, cull, topology, List.of());
    }

    static VoxyGraphicsPipeline compile(Identifier id, Identifier vertexShader, Identifier fragmentShader,
                                        int pushConstantSize, List<BindGroupLayout> bindGroupLayouts,
                                        List<VertexFormat> vertexFormats,
                                        ColorTargetState[] colorTargets,
                                        DepthStencilState depthStencil,
                                        PolygonMode polygonMode, boolean cull,
                                        PrimitiveTopology topology,
                                        Collection<String> defines) {
        if (!VoxyBackend.isVulkan()) {
            throw new UnsupportedOperationException("RenderPearl graphics pipelines require the Vulkan backend");
        }
        var builder = RenderPipeline.builder()
            .withLocation(id)
            .withVertexShader(vertexShader)
            .withFragmentShader(fragmentShader)
            .withPushConstantSize(pushConstantSize)
            .withCull(cull)
            .withPolygonMode(polygonMode)
            .withDepthStencilState(depthStencil)
            .withPrimitiveTopology(topology);
        for (String define : defines) builder.withShaderDefine(define);
        for (BindGroupLayout layout : bindGroupLayouts) builder.withBindGroupLayout(layout);
        for (int i = 0; i < colorTargets.length; i++) builder.withColorTargetState(i, colorTargets[i]);
        for (int i = 0; i < vertexFormats.size(); i++) builder.withVertexBinding(i, vertexFormats.get(i));

        var pending = VoxyGpu.device().compilePipeline(builder.build(), VoxyShaderSource.INSTANCE, Runnable::run);
        try {
            var compiled = pending.get().finishCompile();
            return new PearlGraphicsPipeline(compiled);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while compiling Voxy graphics pipeline " + id, e);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compile Voxy graphics pipeline " + id, e);
        }
    }

    final class PearlGraphicsPipeline implements VoxyGraphicsPipeline {
        private final CompiledRenderPipeline pipeline;

        private PearlGraphicsPipeline(CompiledRenderPipeline pipeline) {
            this.pipeline = pipeline;
        }

        @Override
        public CompiledRenderPipeline pearl() {
            return pipeline;
        }

        @Override
        public void close() {
            pipeline.close();
        }
    }
}
