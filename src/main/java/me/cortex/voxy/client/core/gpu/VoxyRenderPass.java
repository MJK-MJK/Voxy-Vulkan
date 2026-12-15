package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.commands.RenderPass;

/**
 * Backend-neutral render pass handle. OpenGL binds an FBO directly; RenderPearl
 * returns a command-encoder render pass.
 */
public interface VoxyRenderPass extends AutoCloseable {
    default RenderPass pearl() {
        throw new UnsupportedOperationException("This render pass is not backed by RenderPearl");
    }

    @Override
    void close();
}
