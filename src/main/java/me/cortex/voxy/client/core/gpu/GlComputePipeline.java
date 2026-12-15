package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.gl.shader.Shader;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL15C.glBindBuffer;
import static org.lwjgl.opengl.GL30.glBindBufferBase;
import static org.lwjgl.opengl.GL30.glBindBufferRange;
import static org.lwjgl.opengl.GL30C.glUniform1ui;
import static org.lwjgl.opengl.GL31C.GL_UNIFORM_BUFFER;
import static org.lwjgl.opengl.GL43C.GL_DISPATCH_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER;
import static org.lwjgl.opengl.GL43C.glDispatchCompute;
import static org.lwjgl.opengl.GL43C.glDispatchComputeIndirect;

/**
 * OpenGL implementation of the backend-neutral compute pipeline.
 *
 * <p>Reproduces exactly the binding and uniform calls that the migrated core
 * classes previously issued directly, so the OpenGL path is unchanged.</p>
 */
final class GlComputePipeline implements VoxyComputePipeline {
    private final Shader shader;
    private final Map<Integer, DescriptorType> types = new HashMap<>();
    private ByteBuffer pushConstants;

    GlComputePipeline(Shader shader, List<Binding> bindings) {
        this.shader = shader;
        if (bindings != null) {
            for (Binding binding : bindings) this.types.put(binding.index(), binding.type());
        }
    }

    private int glTarget(int binding) {
        return this.types.getOrDefault(binding, DescriptorType.STORAGE_BUFFER) == DescriptorType.UNIFORM_BUFFER
            ? GL_UNIFORM_BUFFER : GL_SHADER_STORAGE_BUFFER;
    }

    @Override
    public void bind() {
        this.shader.bind();
        if (this.pushConstants != null) {
            ByteBuffer values = this.pushConstants.duplicate();
            int location = 0;
            while (values.remaining() >= 4) glUniform1ui(location++, values.getInt());
        }
    }

    @Override
    public void bindBuffer(int binding, VoxyBuffer buffer) {
        glBindBufferBase(glTarget(binding), binding, buffer.glId());
    }

    @Override
    public void bindBufferRange(int binding, VoxyBuffer buffer, long offset, long size) {
        glBindBufferRange(glTarget(binding), binding, buffer.glId(), offset, size);
    }

    @Override
    public void bindTexture(int binding, VoxyTextureView view) {
        // AutoBindingShader-owned textures remain bound from the original code.
    }

    @Override
    public void bindSampler(int binding, VoxySampler sampler) {
        // AutoBindingShader-owned samplers remain bound from the original code.
    }

    @Override
    public void uniform1ui(int location, int value) {
        glUniform1ui(location, value);
    }

    @Override
    public void pushConstants(ByteBuffer data) {
        if (data == null) {
            this.pushConstants = null;
            return;
        }
        ByteBuffer copy = ByteBuffer.allocateDirect(data.remaining()).order(data.order());
        copy.put(data.duplicate()).flip();
        this.pushConstants = copy;
    }

    @Override
    public void dispatch(int groupX, int groupY, int groupZ) {
        glDispatchCompute(groupX, groupY, groupZ);
    }

    @Override
    public void dispatchIndirect(VoxyBuffer buffer, long offset) {
        glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, buffer.glId());
        glDispatchComputeIndirect(offset);
        glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, 0);
    }

    @Override
    public void close() {
        if (!this.shader.isFreed()) this.shader.free();
    }
}
