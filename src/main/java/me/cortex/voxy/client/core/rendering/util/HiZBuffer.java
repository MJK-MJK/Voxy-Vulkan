package me.cortex.voxy.client.core.rendering.util;

import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import me.cortex.voxy.client.core.RenderProperties;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.GlFramebuffer;
import me.cortex.voxy.client.core.gl.GlTexture;
import me.cortex.voxy.client.core.gl.GlVertexArray;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.gpu.VoxyFramebuffer;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxySampler;
import me.cortex.voxy.client.core.gpu.VoxyTexture;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import me.cortex.voxy.client.core.gpu.VoxyVk;
import me.cortex.voxy.client.core.rendering.post.VulkanFullscreenBlit;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.ARBDirectStateAccess.*;
import static org.lwjgl.opengl.ARBShaderImageLoadStore.GL_TEXTURE_FETCH_BARRIER_BIT;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL30C.*;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33C.glDeleteSamplers;
import static org.lwjgl.opengl.GL33C.glSamplerParameteri;
import static org.lwjgl.opengl.GL42C.GL_FRAMEBUFFER_BARRIER_BIT;
import static org.lwjgl.opengl.GL42C.glMemoryBarrier;
import static org.lwjgl.opengl.GL45C.glTextureBarrier;
import static org.lwjgl.vulkan.VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

public class HiZBuffer {
    private final Shader hiz;
    private final GlFramebuffer fb;
    private final int sampler;
    private final int type;
    private GlTexture texture;
    private int levels;
    private int width;
    private int height;
    private final RenderProperties properties;

    private VoxyTexture vkTexture;
    private VoxyTextureView vkView;
    private VoxySampler vkSampler;
    private VulkanFullscreenBlit vkBlit;

    public HiZBuffer(RenderProperties properties) {
        this(properties, GL_DEPTH24_STENCIL8);
    }
    public HiZBuffer(RenderProperties properties, int type) {
        this.type = type;
        if (VoxyBackend.isVulkan()) {
            this.hiz = null;
            this.fb = null;
            this.sampler = 0;
            this.properties = properties;
            return;
        }
        this.fb = new GlFramebuffer().name("HiZ");
        this.sampler = glGenSamplers();
        glNamedFramebufferDrawBuffer(this.fb.id, GL_NONE);
        this.hiz = Shader.make()
                .apply(properties::apply)
                .add(ShaderType.VERTEX, "voxy:hiz/blit.vsh")
                .add(ShaderType.FRAGMENT, "voxy:hiz/blit.fsh")
                .compile()
                .name("HiZ Builder");
        this.properties = properties;
    }

    private void alloc(int width, int height) {
        this.levels = (int)Math.ceil(Math.log(Math.max(width, height))/Math.log(2));
        //We dont care about e.g. 1x1 size texture since you dont get meshlets that big to cover such a large area
        //this.levels -= 1;//Arbitrary size, shinks the max level by alot and saves a significant amount of processing time
        // (could probably increase it to be defined by a max meshlet coverage computation thing)

        //GL_DEPTH_COMPONENT32F //Cant use this as it does not match the depth format of the provided depth buffer
        this.texture = new GlTexture().store(this.type, this.levels, width, height).name("HiZ");
        glTextureParameteri(this.texture.id, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glTextureParameteri(this.texture.id, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(this.texture.id, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glTextureParameteri(this.texture.id, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(this.texture.id, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        glSamplerParameteri(this.sampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        this.width  = width;
        this.height = height;

        this.fb.bind(GL_DEPTH_ATTACHMENT, this.texture, 0).verify();
    }

    public void buildMipChain(int srcDepthTex, int width, int height) {
        if (this.width != Integer.highestOneBit(width) || this.height != Integer.highestOneBit(height)) {
            if (this.texture != null) {
                this.texture.free();
                this.texture = null;
            }
            this.alloc(Integer.highestOneBit(width), Integer.highestOneBit(height));
        }
        glBindVertexArray(GlVertexArray.STATIC_VAO);
        int boundFB = GL11.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        this.hiz.bind();
        glBindFramebuffer(GL_FRAMEBUFFER, this.fb.id);

        glDepthFunc(GL_ALWAYS);
        glDepthMask(true);
        glEnable(GL_DEPTH_TEST);


        glBindTextureUnit(0, srcDepthTex);
        glBindSampler(0, this.sampler);
        glUniform1i(0, 0);
        int cw = this.width;
        int ch = this.height;
        for (int i = 0; i < this.levels; i++) {
            this.fb.bind(GL_DEPTH_ATTACHMENT, this.texture, i);
            glViewport(0, 0, cw, ch); cw = Math.max(cw/2, 1); ch = Math.max(ch/2, 1);
            glDrawArrays(GL_TRIANGLE_FAN, 0, 4);
            glTextureBarrier();
            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT|GL_TEXTURE_FETCH_BARRIER_BIT);
            glTextureParameteri(this.texture.id, GL_TEXTURE_BASE_LEVEL, i);
            glTextureParameteri(this.texture.id, GL_TEXTURE_MAX_LEVEL, i);
            if (i==0) {
                glBindTextureUnit(0, this.texture.id);
            }
        }
        glTextureParameteri(this.texture.id, GL_TEXTURE_BASE_LEVEL, 0);
        glTextureParameteri(this.texture.id, GL_TEXTURE_MAX_LEVEL, 1000);//TODO: CHECK IF ITS -1 or -0

        glDepthFunc(this.properties.closerEqualDepthCompare());
        glDisable(GL_DEPTH_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, boundFB);
        glViewport(0, 0, width, height);
        glBindVertexArray(0);
    }

    public void buildMipChain(VoxyTextureView source, int width, int height) {
        if (!VoxyBackend.isVulkan()) {
            buildMipChain(source.glId(), width, height);
            return;
        }
        int alignedWidth = Integer.highestOneBit(width);
        int alignedHeight = Integer.highestOneBit(height);
        if (this.vkTexture == null || this.width != alignedWidth || this.height != alignedHeight) {
            if (this.vkTexture != null) {
                this.vkTexture.close();
                this.vkView.close();
            }
            this.levels = (int) Math.ceil(Math.log(Math.max(alignedWidth, alignedHeight)) / Math.log(2));
            this.vkTexture = VoxyGpu.createTexture(source.format(), this.levels, alignedWidth, alignedHeight, "HiZ");
            this.vkView = this.vkTexture.createView();
            this.vkSampler = VoxyGpu.createSampler(false, false, 1);
            var layout = BindGroupLayout.builder()
                .withUniform("depthTex", UniformType.COMBINED_IMAGE_SAMPLER)
                .build();
            var defines = new java.util.ArrayList<String>();
            if (this.properties.isReverseZ()) defines.add("USE_REVERSE_Z");
            if (this.properties.isZero2One()) defines.add("USE_ZERO_ONE_DEPTH");
            this.vkBlit = new VulkanFullscreenBlit(
                "hiz", Identifier.parse("voxy:vulkan/hiz/blit-default.vert"),
                Identifier.parse("voxy:vulkan/hiz/blit-default.frag"),
                java.util.List.of(layout), 0, java.util.List.of(), new ColorTargetState[0],
                new DepthStencilState(CompareOp.ALWAYS_PASS, true),
                PrimitiveTopology.TRIANGLE_FAN, 4, defines);
            this.width = alignedWidth;
            this.height = alignedHeight;
        }

        for (int level = 0; level < this.levels; level++) {
            VoxyTextureView previous = level == 0 ? source : this.vkTexture.createView(level - 1, 1);
            VoxyTextureView target = this.vkTexture.createView(level, 1);
            VoxyFramebuffer framebuffer = VoxyGpu.createFramebuffer("HiZ " + level);
            framebuffer.attachDepth(target, 0);
            framebuffer.verify();
            try (var pass = framebuffer.beginPass()) {
                this.vkBlit.draw(pass, pipeline -> pipeline.setUniform(pass.pearl(), "depthTex",
                    previous.pearl(), vkSampler.pearl()));
            }
            framebuffer.close();
            if (level != 0) previous.close();
            target.close();
        }
        VoxyVk.setLayout(VoxyVk.image(this.vkView), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    public VoxyTextureView getHizTextureView() {
        return this.vkView;
    }

    public void free() {
        if (VoxyBackend.isVulkan()) {
            if (this.vkBlit != null) this.vkBlit.close();
            if (this.vkSampler != null) this.vkSampler.close();
            if (this.vkView != null) this.vkView.close();
            if (this.vkTexture != null) this.vkTexture.close();
            return;
        }
        this.fb.free();
        if (this.texture != null) {
            this.texture.free();
            this.texture = null;
        }
        glDeleteSamplers(this.sampler);
        this.hiz.free();
    }

    public int getHizTextureId() {
        return this.texture.id;
    }

    public int getPackedLevels() {
        return (this.width<<16)|this.height;//+1
    }
}
