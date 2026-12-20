package me.cortex.voxy.client.iris;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import me.cortex.voxy.client.core.VoxyBackend;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.sampler.SamplerHolder.TextureBinding;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;

import static org.lwjgl.opengl.GL14C.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL30C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_DEPTH32F_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT32F;

public class VoxySamplers {
    public static void addSamplers(IrisRenderingPipeline pipeline, SamplerHolder samplers) {
        // On the Vulkan backend Voxy renders LoD through its own raw Vulkan
        // graphics pipeline with precompiled SPIR-V; it never samples these
        // GL-backed Iris depth targets. Worse, IrisVoxyRenderPipeline is not
        // constructed on Vulkan, so depthView() would fall back to the GL
        // placeholder below and call glCreateTextures without a GL context,
        // which aborts the JVM inside LWJGL. Skip registration entirely.
        if (VoxyBackend.isVulkan()) return;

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
