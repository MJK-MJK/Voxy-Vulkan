package me.cortex.voxy.client.core.rendering.section.backend.mdic;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import me.cortex.voxy.client.RenderStatistics;
import me.cortex.voxy.client.VoxyClient;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.Capabilities;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.gl.GlVertexArray;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderLoader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyCompute;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxySampler;
import me.cortex.voxy.client.core.gpu.VoxyTexture;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import me.cortex.voxy.client.core.gpu.VoxyVk;
import me.cortex.voxy.client.core.gpu.VulkanLoDPipelines;
import me.cortex.voxy.client.core.model.ModelStore;
import me.cortex.voxy.client.core.rendering.section.backend.AbstractSectionRenderer;
import me.cortex.voxy.client.core.rendering.section.geometry.BasicSectionGeometryData;
import me.cortex.voxy.client.core.rendering.util.DownloadStream;
import me.cortex.voxy.client.core.rendering.util.LightMapHelper;
import me.cortex.voxy.client.core.rendering.util.SharedIndexBuffer;
import me.cortex.voxy.client.core.rendering.util.UploadStream;
import me.cortex.voxy.client.core.util.GPUTiming;
import me.cortex.voxy.common.Logger;
import me.cortex.voxy.common.world.WorldEngine;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static me.cortex.voxy.client.core.gpu.VoxyComputePipeline.DescriptorType.STORAGE_BUFFER;
import static me.cortex.voxy.client.core.gpu.VoxyComputePipeline.DescriptorType.UNIFORM_BUFFER;
import static org.lwjgl.opengl.ARBIndirectParameters.GL_PARAMETER_BUFFER_ARB;
import static org.lwjgl.opengl.ARBIndirectParameters.glMultiDrawElementsIndirectCountARB;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL30.glBindBufferBase;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL40C.GL_DRAW_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;
import static org.lwjgl.opengl.GL43.*;
import static org.lwjgl.opengl.GL45.glBindTextureUnit;
import static org.lwjgl.opengl.NVRepresentativeFragmentTest.GL_REPRESENTATIVE_FRAGMENT_TEST_NV;
import static org.lwjgl.vulkan.VK12.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK12.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK12.VK_IMAGE_LAYOUT_UNDEFINED;

//Uses MDIC to render the sections
public class MDICSectionRenderer extends AbstractSectionRenderer<MDICViewport, BasicSectionGeometryData> {
    public static final Factory<MDICViewport, BasicSectionGeometryData> FACTORY = AbstractSectionRenderer.Factory.create(MDICSectionRenderer.class);

    public static final int MAX_QUADS_PER_DRAW = ((1<<16)/4)-4;//From SharedIndexBuffer

    public static final int OPAQUE_DRAW_COUNT = 400_000;//in draw calls
    public static final int TRANSLUCENT_DRAW_COUNT = 100_000;//in draw calls
    public static final int TEMPORAL_DRAW_COUNT = 100_000;//in draw calls
    private static final int TRANSLUCENT_OFFSET = OPAQUE_DRAW_COUNT;//in draw calls
    private static final int TEMPORAL_OFFSET = TRANSLUCENT_OFFSET+TRANSLUCENT_DRAW_COUNT;//in draw calls
    private static final int STATISTICS_BUFFER_BINDING = 8;

    private final Shader terrainShader;
    private final Shader translucentTerrainShader;
    private final Shader commandGenShader;
    private final Shader prepShader;
    private final Shader cullShader;
    private final Shader prefixSumShader;
    private final Shader translucentGenShader;
    private final GlBuffer uniform;
    private final GlBuffer distanceCountBuffer;
    private final GlBuffer statisticsBuffer;

    private VoxyBuffer vkUniform;
    private VoxyBuffer vkDistanceCountBuffer;
    private VoxyBuffer vkStatisticsBuffer;
    private VoxyComputePipeline vkPrep;
    private VoxyComputePipeline vkCommandGen;
    private VoxyComputePipeline vkPrefixSum;
    private VoxyComputePipeline vkTranslucentGen;
    private VulkanLoDPipelines vkGraphics;
    private List<GpuFormat> vkColorFormats;
    private GpuFormat vkDepthFormat;
    private VoxySampler vkDepthSampler;
    private VoxyTexture vkLightmapTexture;
    private VoxyTextureView vkLightmapView;
    private VoxySampler vkLightmapSampler;
    private VoxyTextureView vkAtlasView;
    private ByteBuffer vkUniformData;

    private final AbstractRenderPipeline pipeline;
    public MDICSectionRenderer(AbstractRenderPipeline pipeline, ModelStore modelStore, BasicSectionGeometryData geometryData) {
        super(pipeline.properties, modelStore, geometryData);
        this.pipeline = pipeline;

        if (VoxyBackend.isVulkan()) {
            this.terrainShader = null;
            this.translucentTerrainShader = null;
            this.commandGenShader = null;
            this.prepShader = null;
            this.cullShader = null;
            this.prefixSumShader = null;
            this.translucentGenShader = null;
            this.uniform = null;
            this.distanceCountBuffer = null;
            this.statisticsBuffer = null;
            initVulkanResources();
            return;
        }

        String vertex = ShaderLoader.parse("voxy:lod/gl46/quads3.vert");
        String taa = pipeline.taaFunction("taaShift");
        if (taa != null) {
            vertex += "\n"+taa;//inject it at the end
        }
        var builder = Shader.make()
                .apply(this.properties::apply)
                .defineIf("TAA_PATCH", taa != null)
                .defineIf("DEBUG_RENDER", false)

                //.defineIf("USE_NV_JANK", Capabilities.INSTANCE.isNvidia)//TODO: fix use capability to try compile the jank thing to see if it can be and use that

                //.defineIf("USE_NV_BARRY", Capabilities.INSTANCE.nvBarryCoords)

                .addSource(ShaderType.VERTEX, vertex);

        //Apply per face tinting
        addDirectionalFaceTint(builder, Minecraft.getInstance().level);

        String frag = ShaderLoader.parse("voxy:lod/gl46/quads.frag");

        String opaqueFrag = pipeline.patchOpaqueShader(this, frag);
        opaqueFrag = opaqueFrag==null?frag:opaqueFrag;

        //TODO: find a more robust/nicer way todo this
        this.terrainShader = tryCompilePatchedOrNormal(builder, opaqueFrag, frag);

        String translucentFrag = pipeline.patchTranslucentShader(this, frag);
        translucentFrag = translucentFrag==null?frag:translucentFrag;

        this.translucentTerrainShader = tryCompilePatchedOrNormal(builder.define("TRANSLUCENT"), translucentFrag, frag);

        if (this.pipeline.hasTAA()) {
            this.cullShader = Shader.make()
                    .apply(this.properties::apply)
                    .addSource(ShaderType.VERTEX, ShaderLoader.parse("voxy:lod/gl46/cull/raster.vert")+"\n\n\n\n"+pipeline.taaFunction("getTAA"))
                    .define("TAA")
                    .add(ShaderType.FRAGMENT, "voxy:lod/gl46/cull/raster.frag")
                    .compile();
        } else {
            this.cullShader = Shader.make()
                    .apply(this.properties::apply)
                    .add(ShaderType.VERTEX, "voxy:lod/gl46/cull/raster.vert")
                    .add(ShaderType.FRAGMENT, "voxy:lod/gl46/cull/raster.frag")
                    .compile();
        }

        this.prepShader = Shader.make()
            .add(ShaderType.COMPUTE, "voxy:lod/gl46/prep.comp")
            .compile();

        this.commandGenShader = Shader.make()
            .define("TRANSLUCENT_WRITE_BASE", 1024)
            .define("TEMPORAL_OFFSET", TEMPORAL_OFFSET)
            .define("MAX_QUADS_PER_DRAW", MAX_QUADS_PER_DRAW)

            .define("TRANSLUCENT_DISTANCE_BUFFER_BINDING", 7)

            .defineIf("HAS_STATISTICS", RenderStatistics.enabled)
            .defineIf("STATISTICS_BUFFER_BINDING", RenderStatistics.enabled, STATISTICS_BUFFER_BINDING)

            .add(ShaderType.COMPUTE, "voxy:lod/gl46/cmdgen.comp")
            .compile();

        this.prefixSumShader = Shader.make()
            //Use subgroup prefix sum if possible otherwise use dodgy... slow prefix sum
            .add(ShaderType.COMPUTE, Capabilities.INSTANCE.subgroup?"voxy:util/prefixsum/inital3.comp":"voxy:util/prefixsum/simple.comp")
            .define("IO_BUFFER", 0)
            .compile();

        this.translucentGenShader = Shader.make()
            .add(ShaderType.COMPUTE, "voxy:lod/gl46/buildtranslucents.comp")
            .define("TRANSLUCENT_WRITE_BASE", 1024)//The size of the prefix sum array
            .define("TRANSLUCENT_DISTANCE_BUFFER_BINDING", 5)
            .define("TRANSLUCENT_OFFSET", TRANSLUCENT_OFFSET)
            .define("MAX_QUADS_PER_DRAW", MAX_QUADS_PER_DRAW)

            .compile();

        this.uniform = new GlBuffer(1024).zero();
        this.distanceCountBuffer = new GlBuffer(1024*4+TRANSLUCENT_DRAW_COUNT*4).zero();
        this.statisticsBuffer = new GlBuffer(1024).zero();
    }

    private static VoxyComputePipeline.Binding ubo(int binding) {
        return new VoxyComputePipeline.Binding(binding, UNIFORM_BUFFER);
    }

    private static VoxyComputePipeline.Binding ssbo(int binding) {
        return new VoxyComputePipeline.Binding(binding, STORAGE_BUFFER);
    }

    private void initVulkanResources() {
        this.vkUniform = VoxyGpu.createBuffer(1024, "Voxy MDIC uniforms");
        this.vkUniform.zero();
        this.vkDistanceCountBuffer = VoxyGpu.createBuffer(1024*4L+TRANSLUCENT_DRAW_COUNT*4, "Voxy MDIC distances");
        this.vkDistanceCountBuffer.zero();
        this.vkStatisticsBuffer = VoxyGpu.createBuffer(1024, "Voxy MDIC statistics");
        this.vkStatisticsBuffer.zero();

        var prepBindings = List.of(ubo(0), ssbo(1), ssbo(2));
        this.vkPrep = VoxyCompute.create("Voxy prep", "voxy:lod/gl46/prep.comp", "default", null, prepBindings);

        var cmdBindings = new ArrayList<VoxyComputePipeline.Binding>();
        cmdBindings.add(ubo(0));
        for (int i = 1; i <= 7; i++) cmdBindings.add(ssbo(i));
        if (RenderStatistics.enabled) cmdBindings.add(ssbo(STATISTICS_BUFFER_BINDING));
        this.vkCommandGen = VoxyCompute.create("Voxy command generation", "voxy:lod/gl46/cmdgen.comp",
            RenderStatistics.enabled ? "statistics" : "default", null, cmdBindings);

        this.vkPrefixSum = VoxyCompute.create("Voxy prefix sum", "voxy:util/prefixsum/inital3.comp",
            "default", null, List.of(ssbo(0)));

        this.vkTranslucentGen = VoxyCompute.create("Voxy translucency generation",
            "voxy:lod/gl46/buildtranslucents.comp", "default", null,
            List.of(ubo(0), ssbo(1), ssbo(2), ssbo(3), ssbo(4), ssbo(5)));

        this.vkUniformData = MemoryUtil.memAlloc(1024).order(ByteOrder.nativeOrder());
        this.vkDepthSampler = VoxyGpu.createSampler(false, false, 1);

        this.vkLightmapTexture = VoxyGpu.createTexture(org.lwjgl.opengl.GL11.GL_RGBA8, 1, 16, 16, "Voxy lightmap sampler");
        ByteBuffer lightmap = ByteBuffer.allocateDirect(16*16*4);
        while (lightmap.hasRemaining()) lightmap.put((byte) 0xFF);
        lightmap.flip();
        this.vkLightmapTexture.upload(0, lightmap);
        this.vkLightmapView = this.vkLightmapTexture.createView();
        this.vkLightmapSampler = VoxyGpu.createSampler(true, false, 1);
        this.vkAtlasView = this.modelStore.textures.createView();
    }

    private void uploadUniformBuffer(MDICViewport viewport) {
        long ptr = UploadStream.INSTANCE.upload(this.uniform, 0, 1024);
        
        var mat = new Matrix4f(viewport.MVP);
        mat.translate(-viewport.innerTranslation.x, -viewport.innerTranslation.y, -viewport.innerTranslation.z);
        mat.getToAddress(ptr); ptr += 4*4*4;

        viewport.section.getToAddress(ptr); ptr += 4*3;

        if (viewport.frameId<0) {
            Logger.error("Frame ID negative, this will cause things to break, wrapping around");
            viewport.frameId &= 0x7fffffff;
        }
        MemoryUtil.memPutInt(ptr, viewport.frameId&0x7fffffff); ptr += 4;
        viewport.innerTranslation.getToAddress(ptr); ptr += 4*3;

        UploadStream.INSTANCE.commit();
    }

    private void uploadUniformBufferVulkan(MDICViewport viewport) {
        long base = MemoryUtil.memAddress(this.vkUniformData);
        MemoryUtil.memSet(base, 0, 1024);

        var mat = new Matrix4f(viewport.MVP);
        mat.translate(-viewport.innerTranslation.x, -viewport.innerTranslation.y, -viewport.innerTranslation.z);
        mat.getToAddress(base);

        viewport.section.getToAddress(base + 4*4*4);

        if (viewport.frameId < 0) {
            Logger.error("Frame ID negative, this will cause things to break, wrapping around");
            viewport.frameId &= 0x7fffffff;
        }
        MemoryUtil.memPutInt(base + 4*4*4 + 4*3, viewport.frameId & 0x7fffffff);
        viewport.innerTranslation.getToAddress(base + 4*4*4 + 4*3 + 4);

        this.vkUniformData.clear().limit(1024);
        this.vkUniform.upload(this.vkUniformData, 0);
    }

    private void bindRenderingBuffers(MDICViewport viewport) {
        glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, this.geometryManager.getGeometryBuffer().glId());
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, this.geometryManager.getMetadataBuffer().glId());
        this.modelStore.bind(3, 4, 0);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, viewport.positionScratchBuffer.glId());
        LightMapHelper.bind(1);
        glBindTextureUnit(2, viewport.depthBoundingBuffer.getDepthTex().id);

        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, SharedIndexBuffer.INSTANCE.id());
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, viewport.drawCallBuffer.glId());
        glBindBuffer(GL_PARAMETER_BUFFER_ARB, viewport.drawCountCallBuffer.glId());
    }

    private void renderTerrain(MDICViewport viewport, long indirectOffset, long drawCountOffset, int maxDrawCount) {
        //RenderLayer.getCutoutMipped().startDrawing();


        glDisable(GL_CULL_FACE);
        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(this.properties.closerEqualDepthCompare());
        this.terrainShader.bind();
        glBindVertexArray(GlVertexArray.STATIC_VAO);//Needs to be before binding
        this.pipeline.setupAndBindOpaque(viewport);
        this.bindRenderingBuffers(viewport);

        glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);//Barrier everything is needed
        glProvokingVertex(GL_FIRST_VERTEX_CONVENTION);

        if (VoxyClient.getOcclusionDebugState()==3) {
            glPolygonMode(GL_FRONT_AND_BACK, GL_LINE);
        }
        glMultiDrawElementsIndirectCountARB(GL_TRIANGLES, GL_UNSIGNED_SHORT, indirectOffset, drawCountOffset, maxDrawCount, 0);
        if (VoxyClient.getOcclusionDebugState()==3) {
            glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
        }

        glEnable(GL_CULL_FACE);
        glBindVertexArray(0);
        glBindSampler(0, 0);
        glBindTextureUnit(0, 0);
        glBindSampler(1, 0);
        glBindTextureUnit(1, 0);

        //RenderLayer.getCutoutMipped().endDrawing();
    }

    @Override
    public void renderOpaque(MDICViewport viewport) {
        if (VoxyBackend.isVulkan()) return;
        if (this.geometryManager.getSectionCount() == 0) return;

        this.uploadUniformBuffer(viewport);

        this.renderTerrain(viewport, 0, 4*3, Math.min((int)(this.geometryManager.getSectionCount()*4.4+128), OPAQUE_DRAW_COUNT));
    }

    @Override
    public void renderTranslucent(MDICViewport viewport) {
        if (VoxyBackend.isVulkan()) return;
        if (this.geometryManager.getSectionCount() == 0) return;

        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

        glDisable(GL_CULL_FACE);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(this.properties.closerEqualDepthCompare());
        this.translucentTerrainShader.bind();
        glBindVertexArray(GlVertexArray.STATIC_VAO);//Needs to be before binding
        this.pipeline.setupAndBindTranslucent(viewport);
        this.bindRenderingBuffers(viewport);

        glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);//Barrier everything is needed
        glProvokingVertex(GL_FIRST_VERTEX_CONVENTION);
        glMultiDrawElementsIndirectCountARB(GL_TRIANGLES, GL_UNSIGNED_SHORT, TRANSLUCENT_OFFSET*5*4, 4*4, Math.min(this.geometryManager.getSectionCount(), TRANSLUCENT_DRAW_COUNT), 0);

        glEnable(GL_CULL_FACE);
        glBindVertexArray(0);
        glBindSampler(0, 0);
        glBindTextureUnit(0, 0);
        glBindSampler(1, 0);
        glBindTextureUnit(1, 0);

        glDisable(GL_BLEND);
    }

    @Override
    public void buildDrawCalls(MDICViewport viewport) {
        if (VoxyBackend.isVulkan()) return;
        if (this.geometryManager.getSectionCount() == 0) return;
        this.uploadUniformBuffer(viewport);
        //Can do a sneeky trick, since the sectionRenderList is a list to things to render, it invokes the culler
        // which only marks visible sections


        {//Dispatch prep
            this.prepShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCountCallBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.getRenderList().glId());
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        }

        GPUTiming.INSTANCE.marker("OT");
        {//Test occlusion
            this.cullShader.bind();
            if (this.pipeline.hasTAA()) this.pipeline.bindUniforms();//Used for shader TAA
            if (Capabilities.INSTANCE.repFragTest) {
                glEnable(GL_REPRESENTATIVE_FRAGMENT_TEST_NV);
            }
            glBindVertexArray(GlVertexArray.STATIC_VAO);
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, this.geometryManager.getMetadataBuffer().glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.visibilityBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, viewport.indirectLookupBuffer.glId());
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER, viewport.drawCountCallBuffer.glId());
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, SharedIndexBuffer.INSTANCE.id());
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(this.properties.closerEqualDepthCompare());
            glColorMask(false, false, false, false);
            glDepthMask(false);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_COMMAND_BARRIER_BIT);
            glDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_BYTE, 6*4);
            glDepthMask(true);
            glColorMask(true, true, true, true);
            glDisable(GL_DEPTH_TEST);
            if (Capabilities.INSTANCE.repFragTest) {
                glDisable(GL_REPRESENTATIVE_FRAGMENT_TEST_NV);
            }
        }

        GPUTiming.INSTANCE.marker("CG");

        {//Generate the commands
            this.distanceCountBuffer.zeroRange(0, 1024*4);
            this.commandGenShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCallBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.drawCountCallBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, this.geometryManager.getMetadataBuffer().glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, viewport.visibilityBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, viewport.indirectLookupBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 6, viewport.positionScratchBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 7, this.distanceCountBuffer.id);

            if (RenderStatistics.enabled) {
                this.statisticsBuffer.zero();
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, STATISTICS_BUFFER_BINDING, this.statisticsBuffer.id);
            }

            glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, viewport.drawCountCallBuffer.glId());
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glDispatchComputeIndirect(0);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);

            if (RenderStatistics.enabled) {
                DownloadStream.INSTANCE.download(this.statisticsBuffer, down->{
                    final int LAYERS = WorldEngine.MAX_LOD_LAYER+1;
                    for (int i = 0; i < LAYERS; i++) {
                        RenderStatistics.visibleSections[i] = MemoryUtil.memGetInt(down.address+i*4L);
                    }

                    for (int i = 0; i < LAYERS; i++) {
                        RenderStatistics.quadCount[i] = MemoryUtil.memGetInt(down.address+LAYERS*4L+i*4L);
                    }
                });
            }
        }

        GPUTiming.INSTANCE.marker("TS");
        {//Do translucency sorting
            this.prefixSumShader.bind();
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, this.distanceCountBuffer.id);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);//Am unsure if is needed
            glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);

            this.translucentGenShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCallBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.drawCountCallBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, this.geometryManager.getMetadataBuffer().glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, viewport.indirectLookupBuffer.glId());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, this.distanceCountBuffer.id);

            glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, viewport.drawCountCallBuffer.glId());//This isnt great but its a nice trick to bound it, even if its inefficent ;-;
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT|GL_UNIFORM_BARRIER_BIT);
            glDispatchComputeIndirect(0);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        }

    }

    @Override
    public void renderTemporal(MDICViewport viewport) {
        if (VoxyBackend.isVulkan()) return;
        if (this.geometryManager.getSectionCount() == 0) return;
        //Render temporal
        this.renderTerrain(viewport, TEMPORAL_OFFSET*5*4, 4*5, Math.min(this.geometryManager.getSectionCount(), TEMPORAL_DRAW_COUNT));
    }

    /** Vulkan path: draw directly into the render pass Sodium/Iris already opened. */
    public void renderVulkan(MDICViewport viewport, RenderPass pass, RenderTarget target,
                             VoxyTextureView depthSamplerView) {
        if (this.geometryManager.getSectionCount() == 0) return;

        // Read the attachments from the actual pass so Iris MRT layouts are
        // represented instead of assuming Sodium's single colour target.
        List<GpuFormat> colorFormats = VoxyVk.colorFormats(pass);
        GpuFormat depthFormat = target.getDepthTexture().getFormat();
        if (this.vkGraphics == null || !colorFormats.equals(this.vkColorFormats) || depthFormat != this.vkDepthFormat) {
            if (this.vkGraphics != null) this.vkGraphics.close();
            this.vkGraphics = new VulkanLoDPipelines(this.properties, colorFormats, depthFormat);
            this.vkColorFormats = colorFormats;
            this.vkDepthFormat = depthFormat;
        }

        uploadUniformBufferVulkan(viewport);

        VkCommandBuffer commandBuffer = VoxyVk.commandBuffer(pass);
        transitionView(commandBuffer, this.vkAtlasView, VK_IMAGE_ASPECT_COLOR_BIT);
        transitionView(commandBuffer, this.vkLightmapView, VK_IMAGE_ASPECT_COLOR_BIT);
        int depthAspect = depthSamplerView.format() != null && depthSamplerView.format().hasDepthAspect()
            ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        transitionView(commandBuffer, depthSamplerView, depthAspect);
        VoxyVk.fullBarrier(commandBuffer);

        // Everything below is recorded into the same command buffer as the
        // draw, so cull results are visible to command generation this frame.
        this.vkPrep.bind();
        this.vkPrep.bindBuffer(0, this.vkUniform);
        this.vkPrep.bindBuffer(1, viewport.drawCountCallBuffer);
        this.vkPrep.bindBuffer(2, viewport.getRenderList());
        this.vkPrep.record(commandBuffer, 1, 1, 1);
        VoxyVk.fullBarrier(commandBuffer);

        this.vkGraphics.setCullResources(this.vkUniform, this.geometryManager.getMetadataBuffer(),
            viewport.visibilityBuffer, viewport.indirectLookupBuffer);
        this.vkGraphics.drawCull(commandBuffer, viewport.drawCountCallBuffer, SharedIndexBuffer.INSTANCE.buffer());
        VoxyVk.fullBarrier(commandBuffer);

        generateDrawCallsVulkan(viewport, commandBuffer);

        this.vkGraphics.setTerrainResources(this.vkUniform, this.geometryManager.getGeometryBuffer(),
            this.modelStore.modelBuffer, this.modelStore.modelColourBuffer, viewport.positionScratchBuffer,
            this.vkAtlasView, this.modelStore.blockSamplerVk, this.vkLightmapView, this.vkLightmapSampler,
            depthSamplerView, this.vkDepthSampler);

        int maxOpaque = Math.min((int)(this.geometryManager.getSectionCount()*4.4f+128), OPAQUE_DRAW_COUNT);
        this.vkGraphics.drawTerrain(commandBuffer, false, viewport.drawCallBuffer, 0,
            viewport.drawCountCallBuffer, 4*3L, maxOpaque, SharedIndexBuffer.INSTANCE.buffer());

        int maxTranslucent = Math.min(this.geometryManager.getSectionCount(), TRANSLUCENT_DRAW_COUNT);
        if (maxTranslucent > 0) {
            this.vkGraphics.drawTerrain(commandBuffer, true, viewport.drawCallBuffer, TRANSLUCENT_OFFSET*5*4L,
                viewport.drawCountCallBuffer, 4*4L, maxTranslucent, SharedIndexBuffer.INSTANCE.buffer());
        }
        VoxyVk.fullBarrier(commandBuffer);
    }

    private void generateDrawCallsVulkan(MDICViewport viewport, VkCommandBuffer commandBuffer) {
        this.vkDistanceCountBuffer.zeroRange(0, 1024*4);
        VoxyVk.fullBarrier(commandBuffer);

        this.vkCommandGen.bind();
        this.vkCommandGen.bindBuffer(0, this.vkUniform);
        this.vkCommandGen.bindBuffer(1, viewport.drawCallBuffer);
        this.vkCommandGen.bindBuffer(2, viewport.drawCountCallBuffer);
        this.vkCommandGen.bindBuffer(3, this.geometryManager.getMetadataBuffer());
        this.vkCommandGen.bindBuffer(4, viewport.visibilityBuffer);
        this.vkCommandGen.bindBuffer(5, viewport.indirectLookupBuffer);
        this.vkCommandGen.bindBuffer(6, viewport.positionScratchBuffer);
        this.vkCommandGen.bindBuffer(7, this.vkDistanceCountBuffer);
        if (RenderStatistics.enabled) {
            this.vkStatisticsBuffer.zero();
            this.vkCommandGen.bindBuffer(STATISTICS_BUFFER_BINDING, this.vkStatisticsBuffer);
        }
        this.vkCommandGen.recordIndirect(commandBuffer, viewport.drawCountCallBuffer, 0);
        VoxyVk.fullBarrier(commandBuffer);

        this.vkPrefixSum.bind();
        this.vkPrefixSum.bindBuffer(0, this.vkDistanceCountBuffer);
        this.vkPrefixSum.record(commandBuffer, 1, 1, 1);
        VoxyVk.fullBarrier(commandBuffer);

        this.vkTranslucentGen.bind();
        this.vkTranslucentGen.bindBuffer(0, this.vkUniform);
        this.vkTranslucentGen.bindBuffer(1, viewport.drawCallBuffer);
        this.vkTranslucentGen.bindBuffer(2, viewport.drawCountCallBuffer);
        this.vkTranslucentGen.bindBuffer(3, this.geometryManager.getMetadataBuffer());
        this.vkTranslucentGen.bindBuffer(4, viewport.indirectLookupBuffer);
        this.vkTranslucentGen.bindBuffer(5, this.vkDistanceCountBuffer);
        this.vkTranslucentGen.recordIndirect(commandBuffer, viewport.drawCountCallBuffer, 0);
        VoxyVk.fullBarrier(commandBuffer);
    }

    private void transitionView(VkCommandBuffer commandBuffer, VoxyTextureView view, int aspect) {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            long image = VoxyVk.image(view);
            VoxyVk.transition(commandBuffer, stack, image,
                VoxyVk.layout(image), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, aspect);
        }
    }

    private void buildDrawCallsVulkan(MDICViewport viewport) {
        uploadUniformBufferVulkan(viewport);

        this.vkPrep.bind();
        this.vkPrep.bindBuffer(0, this.vkUniform);
        this.vkPrep.bindBuffer(1, viewport.drawCountCallBuffer);
        this.vkPrep.bindBuffer(2, viewport.getRenderList());
        this.vkPrep.dispatch(1, 1, 1);
        VoxyGpu.memoryBarrier();

        this.vkDistanceCountBuffer.zeroRange(0, 1024*4);
        this.vkCommandGen.bind();
        this.vkCommandGen.bindBuffer(0, this.vkUniform);
        this.vkCommandGen.bindBuffer(1, viewport.drawCallBuffer);
        this.vkCommandGen.bindBuffer(2, viewport.drawCountCallBuffer);
        this.vkCommandGen.bindBuffer(3, this.geometryManager.getMetadataBuffer());
        this.vkCommandGen.bindBuffer(4, viewport.visibilityBuffer);
        this.vkCommandGen.bindBuffer(5, viewport.indirectLookupBuffer);
        this.vkCommandGen.bindBuffer(6, viewport.positionScratchBuffer);
        this.vkCommandGen.bindBuffer(7, this.vkDistanceCountBuffer);
        if (RenderStatistics.enabled) {
            this.vkStatisticsBuffer.zero();
            this.vkCommandGen.bindBuffer(STATISTICS_BUFFER_BINDING, this.vkStatisticsBuffer);
        }
        this.vkCommandGen.dispatchIndirect(viewport.drawCountCallBuffer, 0);
        VoxyGpu.memoryBarrier();

        this.vkPrefixSum.bind();
        this.vkPrefixSum.bindBuffer(0, this.vkDistanceCountBuffer);
        this.vkPrefixSum.dispatch(1, 1, 1);
        VoxyGpu.memoryBarrier();

        this.vkTranslucentGen.bind();
        this.vkTranslucentGen.bindBuffer(0, this.vkUniform);
        this.vkTranslucentGen.bindBuffer(1, viewport.drawCallBuffer);
        this.vkTranslucentGen.bindBuffer(2, viewport.drawCountCallBuffer);
        this.vkTranslucentGen.bindBuffer(3, this.geometryManager.getMetadataBuffer());
        this.vkTranslucentGen.bindBuffer(4, viewport.indirectLookupBuffer);
        this.vkTranslucentGen.bindBuffer(5, this.vkDistanceCountBuffer);
        this.vkTranslucentGen.dispatchIndirect(viewport.drawCountCallBuffer, 0);
        VoxyGpu.memoryBarrier();
    }

    @Override
    public void addDebug(List<String> lines) {
        super.addDebug(lines);
        //lines.add("SC/GS: " + this.geometryManager.getSectionCount() + "/" + (this.geometryManager.getGeometryUsed()/(1024*1024)));//section count/geometry size (MB)
    }

    @Override
    public MDICViewport createViewport() {
        return new MDICViewport(this.properties, this.geometryManager.getMaxSectionCount());
    }

    @Override
    public void free() {
        if (VoxyBackend.isVulkan()) {
            if (this.vkGraphics != null) this.vkGraphics.close();
            this.vkPrep.close();
            this.vkCommandGen.close();
            this.vkPrefixSum.close();
            this.vkTranslucentGen.close();
            this.vkUniform.close();
            this.vkDistanceCountBuffer.close();
            this.vkStatisticsBuffer.close();
            this.vkAtlasView.close();
            this.vkDepthSampler.close();
            this.vkLightmapView.close();
            this.vkLightmapSampler.close();
            this.vkLightmapTexture.close();
            MemoryUtil.memFree(this.vkUniformData);
            return;
        }
        this.uniform.free();
        this.distanceCountBuffer.free();
        this.translucentTerrainShader.free();
        this.terrainShader.free();
        this.commandGenShader.free();
        this.cullShader.free();
        this.prepShader.free();
        this.translucentGenShader.free();
        this.prefixSumShader.free();
        this.statisticsBuffer.free();
    }
}
