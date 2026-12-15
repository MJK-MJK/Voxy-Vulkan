package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.client.core.gl.GlFramebuffer;

import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_STENCIL_ATTACHMENT;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL45C.glNamedFramebufferTexture;

final class GlFramebufferResource implements VoxyFramebuffer {
    private final GlFramebuffer framebuffer;
    private boolean closed;

    GlFramebufferResource(String label) {
        this.framebuffer = new GlFramebuffer().name(label);
    }

    @Override
    public void attachColor(int index, VoxyTextureView view, int level) {
        glNamedFramebufferTexture(this.framebuffer.id, GL_COLOR_ATTACHMENT0 + index, view.glId(), level);
    }

    @Override
    public void attachDepth(VoxyTextureView view, int level) {
        int attachment = view.format().hasStencilAspect() ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
        glNamedFramebufferTexture(this.framebuffer.id, attachment, view.glId(), level);
    }

    @Override
    public void setDrawBuffers(int... buffers) {
        this.framebuffer.setDrawBuffers(buffers);
    }

    @Override
    public void verify() {
        this.framebuffer.verify();
    }

    @Override
    public void bind() {
        glBindFramebuffer(GL_FRAMEBUFFER, this.framebuffer.id);
    }

    @Override
    public void unbind() {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    @Override
    public int glId() {
        return this.framebuffer.id;
    }

    @Override
    public VoxyRenderPass beginPass() {
        this.bind();
        return new VoxyRenderPass() {
            @Override
            public void close() {
                GlFramebufferResource.this.unbind();
            }
        };
    }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.framebuffer.free();
        }
    }
}
