package me.cortex.voxy.client.core.gpu;

import org.lwjgl.opengl.EXTTextureFilterAnisotropic;

import static org.lwjgl.opengl.GL12C.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL11.GL_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_REPEAT;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T;
import static org.lwjgl.opengl.GL45C.glCreateSamplers;
import static org.lwjgl.opengl.GL45C.glDeleteSamplers;
import static org.lwjgl.opengl.GL45C.glSamplerParameterf;
import static org.lwjgl.opengl.GL45C.glSamplerParameteri;

final class GlSamplerResource implements VoxySampler {
    private final int id;
    private boolean closed;

    GlSamplerResource(boolean linear, boolean repeat, int maxAnisotropy) {
        this.id = glCreateSamplers();
        int filter = linear ? GL_LINEAR : GL_NEAREST;
        int wrap = repeat ? GL_REPEAT : GL_CLAMP_TO_EDGE;
        glSamplerParameteri(this.id, GL_TEXTURE_MIN_FILTER, filter);
        glSamplerParameteri(this.id, GL_TEXTURE_MAG_FILTER, filter);
        glSamplerParameteri(this.id, GL_TEXTURE_WRAP_S, wrap);
        glSamplerParameteri(this.id, GL_TEXTURE_WRAP_T, wrap);
        if (maxAnisotropy > 1) {
            glSamplerParameterf(this.id, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, maxAnisotropy);
        }
    }

    @Override
    public int glId() {
        return this.id;
    }

    @Override
    public void close() {
        if (!this.closed) {
            glDeleteSamplers(this.id);
            this.closed = true;
        }
    }
}
