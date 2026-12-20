package me.cortex.voxy.client.iris;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxyTexture;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.sampler.SamplerHolder.TextureBinding;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;

import static org.lwjgl.opengl.GL14C.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL30C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_DEPTH32F_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT32F;

public class VoxySamplers {
    // Vulkan has no GL context, so the GL-backed depth placeholder cannot be
    // used. The shader patch still references vxDepthTexOpaque/vxDepthTexTrans,
    // so the samplers must resolve to a valid VulkanGpuTextureView or Iris
    // aborts shader compilation ("no sampler registered"). Voxy's Vulkan LoD
    // pipeline renders directly and never samples these, so a 1x1 depth tex is
    // sufficient to keep the shader pack compiling.
    private static VoxyTexture vkPlaceholderTexture;
    private static VoxyTextureView vkPlaceholderView;

    private static synchronized GpuTextureView vulkanPlaceholder() {
        if (vkPlaceholderView == null) {
            vkPlaceholderTexture = VoxyGpu.createTexture(GpuFormat.D32_FLOAT, 1, 1, 1, "Voxy Iris depth placeholder");
            vkPlaceholderView = vkPlaceholderTexture.createView();
        }
        return vkPlaceholderView.pearl();
    }

    public static void addSamplers(IrisRenderingPipeline pipeline, SamplerHolder samplers) {
        var patchData = ((IGetVoxyPatchData) pipeline).voxy$getPatchData();
        if (patchData == null) return;

        String[] opaqueNames = new String[]{"vxDepthTexOpaque"};
        String[] translucentNames = new String[]{"vxDepthTexTrans"};
        /*
        if (IrisShaderPatch.IMPERSONATE_DISTANT_HORIZONS) {
            opaqueNames = new String[]{"vxDepthTexOpaque", "dhDepthTex1"};
            translucentNames = new String[]{"vxDepthTexTrans", "dhDepthTex", "dhDepthTex0"};
        }
        */

        // Iris 1.12.3 no longer registers raw GL texture names. Wrap Voxy's
        // own depth textures as RenderPearl views so the new TextureBinding
        // API can carry them.
        if (VoxyBackend.isVulkan()) {
            // A valid Vulkan depth view keeps the patched shader compiling;
            // Voxy's Vulkan LoD path never samples these bindings.
            samplers.addTextureSampler(new TextureBinding(
                opaqueNames[0],
                VoxySamplers::vulkanPlaceholder,
                () -> GlSampler.MIPPED_NEAREST_NEAREST
            ), false, opaqueNames);

            samplers.addTextureSampler(new TextureBinding(
                translucentNames[0],
                VoxySamplers::vulkanPlaceholder,
                () -> GlSampler.MIPPED_NEAREST_NEAREST
            ), false, translucentNames);
            return;
        }

        samplers.addTextureSampler(new TextureBinding(
            opaqueNames[0],
            () -> depthView(pipeline, false),
            () -> GlSampler.MIPPED_NEAREST_NEAREST
        ), false, opaqueNames);

        samplers.addTextureSampler(new TextureBinding(
            translucentNames[0],
            () -> depthView(pipeline, true),
            () -> GlSampler.MIPPED_NEAREST_NEAREST
        ), false, translucentNames);
    }

    private static GpuTextureView depthView(IrisRenderingPipeline pipeline, boolean translucent) {
        var pipeData = ((IGetIrisVoxyPipelineData) pipeline).voxy$getPipelineData();
        if (pipeData == null || pipeData.thePipeline == null) return GlTextureViewBridge.placeholder();

        var fb = translucent ? pipeData.thePipeline.fbTranslucent : pipeData.thePipeline.fb;
        var texture = fb.getDepthTex();
        if (texture == null) return GlTextureViewBridge.placeholder();

        return GlTextureViewBridge.depthView(texture.id, texture.getWidth(), texture.getHeight(),
            gpuFormat(fb.getFormat()));
    }

    private static GpuFormat gpuFormat(int glFormat) {
        return switch (glFormat) {
            case 0x81A5 -> GpuFormat.D16_UNORM; // GL_DEPTH_COMPONENT16
            case GL_DEPTH24_STENCIL8 -> GpuFormat.D24_UNORM_S8_UINT;
            case GL_DEPTH32F_STENCIL8 -> GpuFormat.D32_FLOAT_S8_UINT;
            case GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT32F -> GpuFormat.D32_FLOAT;
            default -> GpuFormat.D32_FLOAT;
        };
    }
}
