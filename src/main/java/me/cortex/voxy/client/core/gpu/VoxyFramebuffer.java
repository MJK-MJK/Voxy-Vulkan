package me.cortex.voxy.client.core.gpu;

/**
 * Backend-neutral framebuffer/render-target abstraction.
 */
public interface VoxyFramebuffer extends AutoCloseable {
    void attachColor(int index, VoxyTextureView view, int level);

    void attachDepth(VoxyTextureView view, int level);

    void setDrawBuffers(int... buffers);

    void verify();

    void bind();

    void unbind();

    default int glId() {
        throw new UnsupportedOperationException("This framebuffer is not backed by OpenGL");
    }

    VoxyRenderPass beginPass();

    @Override
    void close();
}
