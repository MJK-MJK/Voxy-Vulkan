package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.shader.Shader;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Factory for backend-specific compute pipelines.
 */
public final class VoxyCompute {
    private VoxyCompute() {}

    /**
     * @param glShader existing GLSL program, used on the OpenGL path
     * @param spirv SPIR-V bytecode, required on the Vulkan path
     * @param bindings descriptor bindings used by the Vulkan pipeline
     */
    public static VoxyComputePipeline create(String label, Shader glShader, ByteBuffer spirv,
                                             List<VoxyComputePipeline.Binding> bindings) {
        if (VoxyBackend.isVulkan()) {
            return new PearlComputePipeline(label, spirv, bindings);
        }
        if (glShader == null) {
            throw new IllegalArgumentException("OpenGL compute pipelines require a compiled GL shader");
        }
        return new GlComputePipeline(glShader, bindings);
    }

    /**
     * Creates a compute pipeline, loading SPIR-V from the generated resources
     * when the Vulkan backend is active.
     */
    public static VoxyComputePipeline create(String label, String shaderId, String variant,
                                             Shader glShader, List<VoxyComputePipeline.Binding> bindings) {
        ByteBuffer spirv = VoxyBackend.isVulkan() ? VoxySpirv.load(shaderId, variant) : null;
        return create(label, glShader, spirv, bindings);
    }
}
