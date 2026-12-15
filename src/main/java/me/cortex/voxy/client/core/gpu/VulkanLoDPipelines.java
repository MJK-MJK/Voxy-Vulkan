package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import me.cortex.voxy.client.core.RenderProperties;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK12.*;

/**
 * Raw Vulkan graphics pipelines for Voxy's LoD renderer.
 *
 * <p>These pipelines bind storage buffers and use draw-indirect-count, neither
 * of which RenderPearl's public graphics API exposes in 26.3. They intentionally
 * render into the render pass Minecraft/Sodium already opened, so Voxy can
 * participate in the normal colour and depth targets without a GL-style blit.</p>
 */
public final class VulkanLoDPipelines implements AutoCloseable {
    private record Descriptor(int binding, int type, boolean image) {}

    private record PipelineSet(long pipeline, long layout, long setLayout, long pool, long descriptorSet,
                               List<Descriptor> descriptors) {}

    private static final List<Descriptor> CULL_DESCRIPTORS = List.of(
        new Descriptor(0, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, false),
        new Descriptor(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false)
    );

    private static final List<Descriptor> TERRAIN_DESCRIPTORS = List.of(
        new Descriptor(0, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, false),
        new Descriptor(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(5, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, false),
        new Descriptor(6, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, true),
        new Descriptor(7, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, true),
        new Descriptor(8, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, true)
    );

    private final VkDevice vk;
    private final PipelineSet cull;
    private final PipelineSet opaque;
    private final PipelineSet translucent;
    private final List<Long> modules = new ArrayList<>();
    private boolean closed;

    public VulkanLoDPipelines(RenderProperties properties, List<GpuFormat> colorFormats, GpuFormat depthFormat) {
        this.vk = VoxyVk.device().vkDevice();

        long cullVert = module("/assets/voxy/shaders/spirv/lod/gl46/cull/raster-default.vert.spv");
        long cullFrag = module("/assets/voxy/shaders/spirv/lod/gl46/cull/raster-default.frag.spv");
        long terrainVert = module("/assets/voxy/shaders/spirv/lod/gl46/quads3-default.vert.spv");
        long opaqueFrag = module("/assets/voxy/shaders/spirv/lod/gl46/quads-opaque.frag.spv");
        long translucentFrag = module("/assets/voxy/shaders/spirv/lod/gl46/quads-translucent.frag.spv");

        int compareOp = properties.isReverseZ() ? VK_COMPARE_OP_GREATER_OR_EQUAL : VK_COMPARE_OP_LESS_OR_EQUAL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            this.cull = createPipelineSet(stack, "voxy.lod.cull", List.of(cullVert, cullFrag),
                CULL_DESCRIPTORS, colorFormats, depthFormat, compareOp, false, false, false);
            this.opaque = createPipelineSet(stack, "voxy.lod.opaque", List.of(terrainVert, opaqueFrag),
                TERRAIN_DESCRIPTORS, colorFormats, depthFormat, compareOp, true, true, false);
            this.translucent = createPipelineSet(stack, "voxy.lod.translucent", List.of(terrainVert, translucentFrag),
                TERRAIN_DESCRIPTORS, colorFormats, depthFormat, compareOp, true, true, true);
        }
    }

    private long module(String path) {
        ByteBuffer spirv = VoxySpirv.loadResource(path);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkShaderModuleCreateInfo.calloc(stack)
                .sType$Default()
                .pCode(spirv);
            var out = stack.callocLong(1);
            VoxyVk.check(vkCreateShaderModule(this.vk, info, null, out), "vkCreateShaderModule " + path);
            long module = out.get(0);
            this.modules.add(module);
            return module;
        } finally {
            MemoryUtil.memFree(spirv);
        }
    }

    private PipelineSet createPipelineSet(MemoryStack stack, String label, List<Long> shaderModules,
                                          List<Descriptor> descriptors, List<GpuFormat> colorFormats,
                                          GpuFormat depthFormat, int compareOp, boolean depthWrite,
                                          boolean colorWrites, boolean blend) {
        long setLayout = createDescriptorSetLayout(stack, label, descriptors);
        long layout = createPipelineLayout(stack, label, setLayout);
        long pool = createDescriptorPool(stack, label, descriptors);
        long set = allocateDescriptorSet(stack, pool, setLayout);
        long pipeline = createPipeline(stack, label, shaderModules, layout, colorFormats, depthFormat,
            compareOp, depthWrite, colorWrites, blend);
        return new PipelineSet(pipeline, layout, setLayout, pool, set, descriptors);
    }

    private long createDescriptorSetLayout(MemoryStack stack, String label, List<Descriptor> descriptors) {
        var bindings = VkDescriptorSetLayoutBinding.calloc(descriptors.size(), stack);
        for (int i = 0; i < descriptors.size(); i++) {
            Descriptor descriptor = descriptors.get(i);
            bindings.get(i)
                .binding(descriptor.binding())
                .descriptorType(descriptor.type())
                .descriptorCount(1)
                .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
        }
        var info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
            .sType$Default()
            .pBindings(bindings);
        var out = stack.callocLong(1);
        VoxyVk.check(vkCreateDescriptorSetLayout(this.vk, info, null, out), "vkCreateDescriptorSetLayout " + label);
        return out.get(0);
    }

    private long createPipelineLayout(MemoryStack stack, String label, long setLayout) {
        var info = VkPipelineLayoutCreateInfo.calloc(stack)
            .sType$Default()
            .pSetLayouts(stack.longs(setLayout));
        var out = stack.callocLong(1);
        VoxyVk.check(vkCreatePipelineLayout(this.vk, info, null, out), "vkCreatePipelineLayout " + label);
        return out.get(0);
    }

    private long createDescriptorPool(MemoryStack stack, String label, List<Descriptor> descriptors) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        for (Descriptor descriptor : descriptors) {
            counts.merge(descriptor.type(), 1, Integer::sum);
        }
        var sizes = VkDescriptorPoolSize.calloc(counts.size(), stack);
        int i = 0;
        for (var entry : counts.entrySet()) {
            sizes.get(i++).type(entry.getKey()).descriptorCount(entry.getValue());
        }
        var info = VkDescriptorPoolCreateInfo.calloc(stack)
            .sType$Default()
            .maxSets(1)
            .pPoolSizes(sizes);
        var out = stack.callocLong(1);
        VoxyVk.check(vkCreateDescriptorPool(this.vk, info, null, out), "vkCreateDescriptorPool " + label);
        return out.get(0);
    }

    private long allocateDescriptorSet(MemoryStack stack, long pool, long layout) {
        var info = VkDescriptorSetAllocateInfo.calloc(stack)
            .sType$Default()
            .descriptorPool(pool)
            .pSetLayouts(stack.longs(layout));
        var out = stack.callocLong(1);
        VoxyVk.check(vkAllocateDescriptorSets(this.vk, info, out), "vkAllocateDescriptorSets");
        return out.get(0);
    }

    private long createPipeline(MemoryStack stack, String label, List<Long> shaderModules, long layout,
                                List<GpuFormat> colorFormats, GpuFormat depthFormat, int compareOp,
                                boolean depthWrite, boolean colorWrites, boolean blend) {
        var stages = VkPipelineShaderStageCreateInfo.calloc(shaderModules.size(), stack);
        for (int i = 0; i < shaderModules.size(); i++) {
            stages.get(i)
                .sType$Default()
                .stage(i == 0 ? VK_SHADER_STAGE_VERTEX_BIT : VK_SHADER_STAGE_FRAGMENT_BIT)
                .module(shaderModules.get(i))
                .pName(stack.UTF8("main"));
        }

        var rendering = VkPipelineRenderingCreateInfo.calloc(stack)
            .sType$Default()
            .pColorAttachmentFormats(stack.ints(colorFormats.stream()
                .mapToInt(format -> format == null ? 0 : VulkanConst.toVk(format)).toArray()))
            .colorAttachmentCount(colorFormats.size())
            .depthAttachmentFormat(VulkanConst.toVk(depthFormat));
        if (depthFormat.hasStencilAspect()) {
            rendering.stencilAttachmentFormat(VulkanConst.toVk(depthFormat));
        }

        var vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
        var inputAssembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
            .sType$Default()
            .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
        var viewport = VkPipelineViewportStateCreateInfo.calloc(stack)
            .sType$Default()
            .viewportCount(1)
            .scissorCount(1);
        var raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
            .sType$Default()
            .polygonMode(VK_POLYGON_MODE_FILL)
            .cullMode(VK_CULL_MODE_NONE)
            .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
            .lineWidth(1.0f);
        var multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack)
            .sType$Default()
            .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
        var depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
            .sType$Default()
            .depthTestEnable(true)
            .depthWriteEnable(depthWrite)
            .depthCompareOp(compareOp)
            .stencilTestEnable(false);

        var attachments = VkPipelineColorBlendAttachmentState.calloc(colorFormats.size(), stack);
        for (int i = 0; i < colorFormats.size(); i++) {
            boolean active = colorFormats.get(i) != null;
            int writeMask = active && colorWrites ? VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT : 0;
            var attachment = attachments.get(i).colorWriteMask(writeMask);
            if (blend && active) {
                attachment.blendEnable(true)
                    .srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA)
                    .dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .colorBlendOp(VK_BLEND_OP_ADD)
                    .srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE)
                    .dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .alphaBlendOp(VK_BLEND_OP_ADD);
            }
        }
        var colorBlend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
            .sType$Default()
            .attachmentCount(colorFormats.size())
            .pAttachments(attachments);
        var dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
            .sType$Default()
            .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

        var info = VkGraphicsPipelineCreateInfo.calloc(1, stack)
            .sType$Default()
            .pNext(rendering)
            .stageCount(stages.capacity())
            .pStages(stages)
            .pVertexInputState(vertexInput)
            .pInputAssemblyState(inputAssembly)
            .pViewportState(viewport)
            .pRasterizationState(raster)
            .pMultisampleState(multisample)
            .pDepthStencilState(depthStencil)
            .pColorBlendState(colorBlend)
            .pDynamicState(dynamic)
            .layout(layout)
            .renderPass(VK_NULL_HANDLE)
            .subpass(0);
        var out = stack.callocLong(1);
        VoxyVk.check(vkCreateGraphicsPipelines(this.vk, VK_NULL_HANDLE, info, null, out),
            "vkCreateGraphicsPipelines " + label);
        return out.get(0);
    }

    public void setCullResources(VoxyBuffer uniform, VoxyBuffer metadata, VoxyBuffer visibility,
                                 VoxyBuffer indirectLookup) {
        update(this.cull, Map.of(
            0, BufferResource.of(uniform),
            1, BufferResource.of(metadata),
            2, BufferResource.of(visibility),
            3, BufferResource.of(indirectLookup)
        ), Map.of());
    }

    public void setTerrainResources(VoxyBuffer uniform, VoxyBuffer geometry, VoxyBuffer model,
                                    VoxyBuffer modelColours, VoxyBuffer positions,
                                    VoxyTextureView atlas, VoxySampler atlasSampler,
                                    VoxyTextureView lightmap, VoxySampler lightmapSampler,
                                    VoxyTextureView depth, VoxySampler depthSampler) {
        Map<Integer, BufferResource> buffers = Map.of(
            0, BufferResource.of(uniform),
            1, BufferResource.of(geometry),
            3, BufferResource.of(model),
            4, BufferResource.of(modelColours),
            5, BufferResource.of(positions)
        );
        Map<Integer, ImageResource> images = Map.of(
            6, new ImageResource(atlas, atlasSampler),
            7, new ImageResource(lightmap, lightmapSampler),
            8, new ImageResource(depth, depthSampler)
        );
        update(this.opaque, buffers, images);
        update(this.translucent, buffers, images);
    }

    private record BufferResource(long handle, long offset, long range) {
        static BufferResource of(VoxyBuffer buffer) {
            return new BufferResource(VoxyVk.buffer(buffer), 0, buffer.size());
        }
    }

    private record ImageResource(VoxyTextureView view, VoxySampler sampler) {}

    private void update(PipelineSet set, Map<Integer, BufferResource> buffers, Map<Integer, ImageResource> images) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var writes = VkWriteDescriptorSet.calloc(set.descriptors().size(), stack);
            for (int i = 0; i < set.descriptors().size(); i++) {
                Descriptor descriptor = set.descriptors().get(i);
                var write = writes.get(i)
                    .sType$Default()
                    .dstSet(set.descriptorSet())
                    .dstBinding(descriptor.binding())
                    .descriptorCount(1)
                    .descriptorType(descriptor.type());
                if (descriptor.image()) {
                    ImageResource resource = images.get(descriptor.binding());
                    if (resource == null) continue;
                    var info = VkDescriptorImageInfo.calloc(1, stack)
                        .sampler(VoxyVk.sampler(resource.sampler()))
                        .imageView(VoxyVk.imageView(resource.view()))
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    write.pImageInfo(info);
                } else {
                    BufferResource resource = buffers.get(descriptor.binding());
                    if (resource == null) continue;
                    var info = VkDescriptorBufferInfo.calloc(1, stack)
                        .buffer(resource.handle())
                        .offset(resource.offset())
                        .range(resource.range());
                    write.pBufferInfo(info);
                }
            }
            vkUpdateDescriptorSets(this.vk, writes, null);
        }
    }

    /** Draws the cull pass with a fixed indirect count (one draw). */
    public void drawCull(VkCommandBuffer commandBuffer, VoxyBuffer drawCountBuffer, VoxyBuffer indexBuffer) {
        bind(commandBuffer, this.cull, indexBuffer);
        vkCmdDrawIndexedIndirect(commandBuffer, VoxyVk.buffer(drawCountBuffer), 6L * 4, 1,
            VkDrawIndexedIndirectCommand.SIZEOF);
    }

    /** Draws terrain using the GPU-generated draw count. */
    public void drawTerrain(VkCommandBuffer commandBuffer, boolean translucent, VoxyBuffer drawCalls,
                            long drawOffset, VoxyBuffer drawCountBuffer, long countOffset,
                            int maxDrawCount, VoxyBuffer indexBuffer) {
        bind(commandBuffer, translucent ? this.translucent : this.opaque, indexBuffer);
        vkCmdDrawIndexedIndirectCount(commandBuffer, VoxyVk.buffer(drawCalls), drawOffset,
            VoxyVk.buffer(drawCountBuffer), countOffset, maxDrawCount, VkDrawIndexedIndirectCommand.SIZEOF);
    }

    private void bind(VkCommandBuffer commandBuffer, PipelineSet set, VoxyBuffer indexBuffer) {
        vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, set.pipeline());
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, set.layout(),
                0, stack.longs(set.descriptorSet()), null);
        }
        vkCmdBindIndexBuffer(commandBuffer, VoxyVk.buffer(indexBuffer), 0, VK_INDEX_TYPE_UINT16);
    }

    @Override
    public void close() {
        if (this.closed) return;
        this.closed = true;
        for (PipelineSet set : List.of(this.cull, this.opaque, this.translucent)) {
            vkDestroyPipeline(this.vk, set.pipeline(), null);
            vkDestroyDescriptorPool(this.vk, set.pool(), null);
            vkDestroyPipelineLayout(this.vk, set.layout(), null);
            vkDestroyDescriptorSetLayout(this.vk, set.setLayout(), null);
        }
        for (long module : this.modules) {
            vkDestroyShaderModule(this.vk, module, null);
        }
    }
}
