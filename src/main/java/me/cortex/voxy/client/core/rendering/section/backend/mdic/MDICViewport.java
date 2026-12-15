package me.cortex.voxy.client.core.rendering.section.backend.mdic;

import me.cortex.voxy.client.core.RenderProperties;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;

public class MDICViewport extends Viewport<MDICViewport> {
    public final VoxyBuffer drawCountCallBuffer = VoxyGpu.createBuffer(1024, "Voxy draw counts");
    public final VoxyBuffer drawCallBuffer = VoxyGpu.createBuffer(
        5L*4*(MDICSectionRenderer.OPAQUE_DRAW_COUNT + MDICSectionRenderer.TRANSLUCENT_DRAW_COUNT
            + MDICSectionRenderer.TEMPORAL_DRAW_COUNT), "Voxy draw calls");
    public final VoxyBuffer positionScratchBuffer = VoxyGpu.createBuffer(8L*400000, "Voxy position scratch");
    public final VoxyBuffer indirectLookupBuffer = VoxyGpu.createBuffer(
        HierarchicalOcclusionTraverser.MAX_QUEUE_SIZE*4L+4, "Voxy indirect lookup");
    public final VoxyBuffer visibilityBuffer;

    public MDICViewport(RenderProperties properties, int maxSectionCount) {
        super(properties);
        this.visibilityBuffer = VoxyGpu.createBuffer(maxSectionCount*4L, "Voxy section visibility");
        this.drawCountCallBuffer.zero();
        this.drawCallBuffer.zero();
        this.positionScratchBuffer.zero();
        this.indirectLookupBuffer.zero();
        this.visibilityBuffer.zero();
    }

    @Override
    protected void delete0() {
        super.delete0();
        this.visibilityBuffer.close();
        this.indirectLookupBuffer.close();
        this.drawCountCallBuffer.close();
        this.drawCallBuffer.close();
        this.positionScratchBuffer.close();
    }

    @Override
    public VoxyBuffer getRenderList() {
        return this.indirectLookupBuffer;
    }
}
