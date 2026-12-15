package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Raw Vulkan compute pipeline built on the device RenderPearl already owns.
 *
 * <p>RenderPearl 26.3 does not expose compute dispatch through its public
 * command API, so this implementation reaches the shared Vulkan device through
 * the backend handle. It accepts SPIR-V directly; GLSL sources still need to be
 * compiled offline before the Vulkan path can run Voxy's compute passes.</p>
 */
final class PearlComputePipeline implements VoxyComputePipeline {
    private final VulkanDevice backend;
    private final VkDevice vk;
    private final VkQueue queue;
    private final int queueFamilyIndex;
    private final Map<Integer, DescriptorType> types = new HashMap<>();

    private final long descriptorSetLayout;
    private final long pipelineLayout;
    private final long shaderModule;
    private final long pipeline;
    private final long descriptorPool;
    private final long descriptorSet;
    private final long commandPool;
    private final long fence;
    private ByteBuffer pushConstants;
    private final int[] uintUniforms;
    private final Map<Long, LayoutTransition> pendingTransitions = new HashMap<>();

    private static final int MAX_PUSH_CONSTANTS = 128;

    private boolean closed;

    PearlComputePipeline(String label, ByteBuffer spirv, List<Binding> bindings) {
        if (spirv == null) {
            throw new IllegalArgumentException("Vulkan compute pipelines require SPIR-V bytecode");
        }
        this.backend = VoxyGpu.vulkanDevice();
        this.vk = this.backend.vkDevice();
        this.queue = this.backend.graphicsQueue().vkQueue();
        this.queueFamilyIndex = this.backend.graphicsQueue().queueFamilyIndex();
        this.uintUniforms = new int[MAX_PUSH_CONSTANTS / 4];
        for (Binding binding : bindings) this.types.put(binding.index(), binding.type());

        try (MemoryStack stack = MemoryStack.stackPush()) {
            this.descriptorSetLayout = createDescriptorSetLayout(stack, bindings);
            this.pipelineLayout = createPipelineLayout(stack, this.descriptorSetLayout);
            this.shaderModule = createShaderModule(stack, spirv);
            this.pipeline = createPipeline(stack, label, this.shaderModule, this.pipelineLayout);
            this.descriptorPool = createDescriptorPool(stack, bindings);
            this.descriptorSet = allocateDescriptorSet(stack, this.descriptorPool, this.descriptorSetLayout);
            this.commandPool = createCommandPool(stack, this.queueFamilyIndex);
            this.fence = createFence(stack);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to create Vulkan compute pipeline: " + label, e);
        }
    }

    private long createDescriptorSetLayout(MemoryStack stack, List<Binding> bindings) {
        var entries = VkDescriptorSetLayoutBinding.calloc(bindings.size(), stack);
        for (int i = 0; i < bindings.size(); i++) {
            Binding binding = bindings.get(i);
            entries.position(i)
                .binding(binding.index())
                .descriptorType(vkDescriptorType(binding.type()))
                .descriptorCount(1)
                .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
        }
        entries.flip();
        var info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
            .pBindings(entries);
        var out = stack.mallocLong(1);
        check(vkCreateDescriptorSetLayout(this.vk, info, null, out), "vkCreateDescriptorSetLayout");
        return out.get(0);
    }

    private long createPipelineLayout(MemoryStack stack, long setLayout) {
        var ranges = VkPushConstantRange.calloc(1, stack)
            .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
            .offset(0)
            .size(MAX_PUSH_CONSTANTS);
        var info = VkPipelineLayoutCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
            .pSetLayouts(stack.longs(setLayout))
            .pPushConstantRanges(ranges);
        var out = stack.mallocLong(1);
        check(vkCreatePipelineLayout(this.vk, info, null, out), "vkCreatePipelineLayout");
        return out.get(0);
    }

    private long createShaderModule(MemoryStack stack, ByteBuffer spirv) {
        var info = VkShaderModuleCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
            .pCode(spirv.duplicate());
        var out = stack.mallocLong(1);
        check(vkCreateShaderModule(this.vk, info, null, out), "vkCreateShaderModule");
        return out.get(0);
    }

    private long createPipeline(MemoryStack stack, String label, long module, long layout) {
        var stage = VkPipelineShaderStageCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
            .stage(VK_SHADER_STAGE_COMPUTE_BIT)
            .module(module)
            .pName(stack.UTF8("main"));
        var info = VkComputePipelineCreateInfo.calloc(1, stack)
            .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
            .stage(stage)
            .layout(layout);
        var out = stack.mallocLong(1);
        check(vkCreateComputePipelines(this.vk, VK_NULL_HANDLE, info, null, out), "vkCreateComputePipelines (" + label + ")");
        return out.get(0);
    }

    private long createDescriptorPool(MemoryStack stack, List<Binding> bindings) {
        var sizes = VkDescriptorPoolSize.calloc(bindings.size(), stack);
        for (int i = 0; i < bindings.size(); i++) {
            sizes.position(i)
                .type(vkDescriptorType(bindings.get(i).type()))
                .descriptorCount(1);
        }
        sizes.flip();
        var info = VkDescriptorPoolCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
            .maxSets(1)
            .pPoolSizes(sizes);
        var out = stack.mallocLong(1);
        check(vkCreateDescriptorPool(this.vk, info, null, out), "vkCreateDescriptorPool");
        return out.get(0);
    }

    private long allocateDescriptorSet(MemoryStack stack, long pool, long layout) {
        var info = VkDescriptorSetAllocateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
            .descriptorPool(pool)
            .pSetLayouts(stack.longs(layout));
        var out = stack.mallocLong(1);
        check(vkAllocateDescriptorSets(this.vk, info, out), "vkAllocateDescriptorSets");
        return out.get(0);
    }

    private long createCommandPool(MemoryStack stack, int familyIndex) {
        var info = VkCommandPoolCreateInfo.calloc(stack)
            .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
            .queueFamilyIndex(familyIndex)
            .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
        var out = stack.mallocLong(1);
        check(vkCreateCommandPool(this.vk, info, null, out), "vkCreateCommandPool");
        return out.get(0);
    }

    private long createFence(MemoryStack stack) {
        var info = VkFenceCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
        var out = stack.mallocLong(1);
        check(vkCreateFence(this.vk, info, null, out), "vkCreateFence");
        return out.get(0);
    }

    @Override
    public void bind() {
        // Descriptor set and pipeline are bound at dispatch time.
    }

    @Override
    public void uniform1ui(int location, int value) {
        if (location < 0 || location >= this.uintUniforms.length) {
            throw new IllegalArgumentException("Uniform location out of range: " + location);
        }
        this.uintUniforms[location] = value;
        ByteBuffer packed = ByteBuffer.allocateDirect(this.uintUniforms.length * 4)
            .order(java.nio.ByteOrder.nativeOrder());
        for (int v : this.uintUniforms) packed.putInt(v);
        packed.flip();
        this.pushConstants = packed;
    }

    @Override
    public void pushConstants(ByteBuffer data) {
        if (this.closed) throw new IllegalStateException("Compute pipeline is closed");
        if (data == null) {
            this.pushConstants = null;
            return;
        }
        if (data.remaining() > MAX_PUSH_CONSTANTS) {
            throw new IllegalArgumentException("Push constant data exceeds " + MAX_PUSH_CONSTANTS + " bytes");
        }
        ByteBuffer copy = ByteBuffer.allocateDirect(data.remaining()).order(data.order());
        copy.put(data.duplicate()).flip();
        this.pushConstants = copy;
    }

    @Override
    public void bindBuffer(int binding, VoxyBuffer buffer) {
        long vkBuffer = ((VulkanGpuBuffer) buffer.pearl()).vkBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkDescriptorBufferInfo.calloc(1, stack);
            info.buffer(vkBuffer).offset(0).range(VK_WHOLE_SIZE);
            var write = VkWriteDescriptorSet.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(this.descriptorSet)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(vkDescriptorType(this.types.get(binding)))
                .pBufferInfo(info);
            vkUpdateDescriptorSets(this.vk, write, null);
        }
    }

    @Override
    public void bindBufferRange(int binding, VoxyBuffer buffer, long offset, long size) {
        long vkBuffer = ((VulkanGpuBuffer) buffer.pearl()).vkBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkDescriptorBufferInfo.calloc(1, stack);
            info.buffer(vkBuffer).offset(offset).range(size);
            var write = VkWriteDescriptorSet.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(this.descriptorSet)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(vkDescriptorType(this.types.get(binding)))
                .pBufferInfo(info);
            vkUpdateDescriptorSets(this.vk, write, null);
        }
    }

    @Override
    public void bindTexture(int binding, VoxyTextureView view) {
        bindTexture(binding, view, null);
    }

    @Override
    public void bindTexture(int binding, VoxyTextureView view, VoxySampler sampler) {
        DescriptorType type = this.types.get(binding);
        if (type == null) {
            throw new IllegalStateException("Binding " + binding + " is not declared by this pipeline");
        }
        long imageView = view.vkImageView();
        long image = view.vkImage();
        boolean sampled = type != DescriptorType.STORAGE_IMAGE;
        int layout = sampled ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL;
        if (image != VK_NULL_HANDLE) {
            int oldLayout = VoxyVk.layout(image);
            if (oldLayout == VK_IMAGE_LAYOUT_UNDEFINED && sampled && view.format() != null && view.format().hasDepthAspect()) {
                oldLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            }
            int aspect = view.format() != null && view.format().hasDepthAspect()
                ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
            this.pendingTransitions.put(image, new LayoutTransition(oldLayout, layout, aspect));
        }
        long vkSampler = sampler == null ? VK_NULL_HANDLE : ((VulkanGpuSampler) sampler.pearl()).vkSampler();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkDescriptorImageInfo.calloc(1, stack);
            info.sampler(vkSampler).imageView(imageView).imageLayout(layout);
            var write = VkWriteDescriptorSet.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(this.descriptorSet)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(vkDescriptorType(type))
                .pImageInfo(info);
            vkUpdateDescriptorSets(this.vk, write, null);
        }
    }

    @Override
    public void bindSampler(int binding, VoxySampler sampler) {
        long vkSampler = ((VulkanGpuSampler) sampler.pearl()).vkSampler();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = VkDescriptorImageInfo.calloc(1, stack);
            info.sampler(vkSampler).imageView(VK_NULL_HANDLE).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            var write = VkWriteDescriptorSet.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(this.descriptorSet)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER)
                .pImageInfo(info);
            vkUpdateDescriptorSets(this.vk, write, null);
        }
    }

    @Override
    public void dispatch(int groupX, int groupY, int groupZ) {
        submit(commandBuffer -> vkCmdDispatch(commandBuffer, groupX, groupY, groupZ));
    }

    @Override
    public void dispatchIndirect(VoxyBuffer buffer, long offset) {
        long vkBuffer = ((VulkanGpuBuffer) buffer.pearl()).vkBuffer();
        submit(commandBuffer -> vkCmdDispatchIndirect(commandBuffer, vkBuffer, offset));
    }

    @Override
    public void record(VkCommandBuffer commandBuffer, int groupX, int groupY, int groupZ) {
        recordCommands(commandBuffer, cb -> vkCmdDispatch(cb, groupX, groupY, groupZ));
    }

    @Override
    public void recordIndirect(VkCommandBuffer commandBuffer, VoxyBuffer buffer, long offset) {
        long vkBuffer = ((VulkanGpuBuffer) buffer.pearl()).vkBuffer();
        recordCommands(commandBuffer, cb -> vkCmdDispatchIndirect(cb, vkBuffer, offset));
    }

    private void submit(DispatchConsumer dispatch) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                .commandPool(this.commandPool)
                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandBufferCount(1);
            var buffers = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(this.vk, allocInfo, buffers), "vkAllocateCommandBuffers");
            var commandBuffer = new VkCommandBuffer(buffers.get(0), this.vk);

            var beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");

            recordCommands(commandBuffer, dispatch);

            check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");

            var submitInfo = VkSubmitInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.pointers(commandBuffer));
            check(vkResetFences(this.vk, stack.longs(this.fence)), "vkResetFences");
            check(vkQueueSubmit(this.queue, submitInfo, this.fence), "vkQueueSubmit");
            check(vkWaitForFences(this.vk, stack.longs(this.fence), true, Long.MAX_VALUE), "vkWaitForFences");

            vkFreeCommandBuffers(this.vk, this.commandPool, commandBuffer);
        }
    }

    private void recordCommands(VkCommandBuffer commandBuffer, DispatchConsumer dispatch) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var globalBarrier = VkMemoryBarrier.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, globalBarrier, null, null);

            for (var entry : this.pendingTransitions.entrySet()) {
                LayoutTransition transition = entry.getValue();
                VoxyVk.transition(commandBuffer, stack, entry.getKey(),
                    transition.oldLayout(), transition.newLayout(), transition.aspectMask());
            }

            vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
            vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                this.pipelineLayout, 0, stack.longs(this.descriptorSet), null);
            if (this.pushConstants != null && this.pushConstants.hasRemaining()) {
                vkCmdPushConstants(commandBuffer, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT,
                    0, this.pushConstants.duplicate());
            }
            dispatch.accept(commandBuffer);

            var postBarrier = VkMemoryBarrier.calloc(1, stack)
                .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT);
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, postBarrier, null, null);
            this.pendingTransitions.clear();
        }
    }

    private static int vkDescriptorType(DescriptorType type) {
        return switch (type) {
            case STORAGE_BUFFER -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case UNIFORM_BUFFER -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case STORAGE_IMAGE -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case SAMPLED_IMAGE -> VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
            case COMBINED_IMAGE_SAMPLER -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case SAMPLER -> VK_DESCRIPTOR_TYPE_SAMPLER;
        };
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan error " + result);
        }
    }

    @Override
    public void close() {
        if (this.closed) return;
        this.closed = true;
        vkDestroyPipeline(this.vk, this.pipeline, null);
        vkDestroyPipelineLayout(this.vk, this.pipelineLayout, null);
        vkDestroyShaderModule(this.vk, this.shaderModule, null);
        vkDestroyDescriptorPool(this.vk, this.descriptorPool, null);
        vkDestroyDescriptorSetLayout(this.vk, this.descriptorSetLayout, null);
        vkDestroyCommandPool(this.vk, this.commandPool, null);
        vkDestroyFence(this.vk, this.fence, null);
    }

    private interface DispatchConsumer {
        void accept(VkCommandBuffer commandBuffer);
    }

    private record LayoutTransition(int oldLayout, int newLayout, int aspectMask) {}
}
