package me.cortex.voxy.client.core.model;

import me.cortex.voxy.client.core.RenderResourceReuse;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.GlTexture;
import me.cortex.voxy.client.core.gpu.GlBufferView;
import me.cortex.voxy.client.core.gpu.GlTextureHandle;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxySampler;
import me.cortex.voxy.client.core.gpu.VoxyTexture;
import me.cortex.voxy.common.util.GlobalCleaner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;

import java.lang.ref.Cleaner;

import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_NEAREST_MIPMAP_LINEAR;
import static org.lwjgl.opengl.GL12C.GL_TEXTURE_MAX_LOD;
import static org.lwjgl.opengl.GL12C.GL_TEXTURE_MIN_LOD;
import static org.lwjgl.opengl.GL30.glBindBufferBase;
import static org.lwjgl.opengl.GL33.*;
import static org.lwjgl.opengl.GL33C.glSamplerParameteri;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER;
import static org.lwjgl.opengl.GL45.glBindTextureUnit;

public class ModelStore {
    public static final int MODEL_SIZE = 64;
    private Cleaner.Cleanable ref;
    public final VoxyBuffer modelBuffer;
    public final VoxyBuffer modelColourBuffer;
    public final VoxyTexture textures;
    private final boolean ownsTexture;
    public final int blockSampler;
    public final VoxySampler blockSamplerVk;

    public ModelStore() {
        this.modelBuffer = VoxyGpu.createBuffer(MODEL_SIZE * (1<<16), "Voxy model data");
        this.modelColourBuffer = VoxyGpu.createBuffer(4 * (1<<16), "Voxy model colours");

        int mipLvl = ((TextureAtlas) Minecraft.getInstance().getTextureManager()
                .getTexture(Identifier.fromNamespaceAndPath("minecraft", "textures/atlas/blocks.png")))
                .maxMipLevel;

        if (VoxyBackend.isVulkan()) {
            this.blockSampler = -1;
            this.blockSamplerVk = VoxyGpu.createSampler(true, false, mipLvl);
            this.textures = VoxyGpu.createTexture(org.lwjgl.opengl.GL11.GL_RGBA8,
                ModelFactory.LAYERS, ModelFactory.MODEL_TEXTURE_SIZE*3*256,
                ModelFactory.MODEL_TEXTURE_SIZE*2*256, "Voxy model atlas");
            this.ownsTexture = true;
            this.ref = null;
        } else {
            this.blockSamplerVk = null;
            GlTexture atlas = RenderResourceReuse.getOrCreateModelStoreTextureAtlas();
            this.textures = GlTextureHandle.of(atlas);
            this.ownsTexture = false;
            this.ref = GlobalCleaner.CLEANER.register(this, () -> RenderResourceReuse.giveBackModelStoreTextureAtlas(atlas));
            this.blockSampler = glGenSamplers();
            glSamplerParameteri(this.blockSampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_LINEAR);
            glSamplerParameteri(this.blockSampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glSamplerParameteri(this.blockSampler, GL_TEXTURE_MIN_LOD, 0);
            glSamplerParameteri(this.blockSampler, GL_TEXTURE_MAX_LOD, mipLvl);
        }
    }

    public void free() {
        this.modelBuffer.close();
        this.modelColourBuffer.close();
        if (this.ref != null) this.ref.clean();
        if (this.blockSamplerVk != null) this.blockSamplerVk.close();
        if (this.ownsTexture) this.textures.close();
        if (VoxyBackend.isOpenGL()) glDeleteSamplers(this.blockSampler);
    }

    public void bind(int modelBindingIndex, int colourBindingIndex, int textureBindingIndex) {
        if (VoxyBackend.isVulkan()) return;
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, modelBindingIndex, this.modelBuffer.glId());
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, colourBindingIndex, this.modelColourBuffer.glId());
        glBindTextureUnit(textureBindingIndex, this.textures.glId());
        glBindSampler(textureBindingIndex, this.blockSampler);
    }
}
