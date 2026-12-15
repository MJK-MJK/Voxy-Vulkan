package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

final class PearlFramebufferResource implements VoxyFramebuffer {
    private final String label;
    private final List<GpuTextureView> colors = new ArrayList<>();
    private GpuTextureView depth;
    private int width;
    private int height;

    PearlFramebufferResource(String label) {
        this.label = label;
    }

    @Override
    public void attachColor(int index, VoxyTextureView view, int level) {
        while (this.colors.size() <= index) this.colors.add(null);
        GpuTextureView attachment = level <= 0 ? view.pearl()
            : VoxyGpu.device().createTextureView(view.pearl().texture(), level, 1);
        this.colors.set(index, attachment);
        this.width = Math.max(this.width, attachment.getWidth(0));
        this.height = Math.max(this.height, attachment.getHeight(0));
    }

    @Override
    public void attachDepth(VoxyTextureView view, int level) {
        this.depth = level <= 0 ? view.pearl()
            : VoxyGpu.device().createTextureView(view.pearl().texture(), level, 1);
        this.width = Math.max(this.width, this.depth.getWidth(0));
        this.height = Math.max(this.height, this.depth.getHeight(0));
    }

    @Override
    public void setDrawBuffers(int... buffers) {
        // RenderPassDescriptor derives draw buffers from the attached views.
    }

    @Override
    public void verify() {
        if (this.width <= 0 || this.height <= 0) {
            throw new IllegalStateException("Render target has no attachments: " + this.label);
        }
    }

    @Override
    public void bind() {
        // RenderPearl render passes are explicit; no global bind state exists.
    }

    @Override
    public void unbind() {
        // RenderPearl render passes are explicit; no global bind state exists.
    }

    @Override
    public VoxyRenderPass beginPass() {
        this.verify();
        var builder = RenderPassDescriptor.builder(() -> this.label);
        for (GpuTextureView color : this.colors) {
            if (color == null) builder.withUnusedColorAttachment();
            else builder.withColorAttachment(color, Optional.empty());
        }
        if (this.depth != null) builder.withDepthAttachment(this.depth, OptionalDouble.empty());
        builder.withRenderArea(new RenderPass.RenderArea(0, 0, this.width, this.height));

        CommandEncoder encoder = VoxyGpu.device().createCommandEncoder();
        RenderPass pass = encoder.createRenderPass(builder.build());
        return new VoxyRenderPass() {
            @Override
            public RenderPass pearl() {
                return pass;
            }

            @Override
            public void close() {
                pass.close();
                encoder.submit();
            }
        };
    }

    @Override
    public void close() {
        // Views are owned by their textures, so nothing to free here.
    }
}
