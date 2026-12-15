package me.cortex.voxy.client.core.rendering.section.geometry;

import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.Capabilities;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.gpu.GlBufferView;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.common.Logger;
import me.cortex.voxy.common.util.ThreadUtils;

import static org.lwjgl.opengl.ARBSparseBuffer.GL_SPARSE_STORAGE_BIT_ARB;
import static org.lwjgl.opengl.ARBSparseBuffer.glBufferPageCommitmentARB;
import static org.lwjgl.opengl.GL15C.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15C.glBindBuffer;

public class BasicSectionGeometryData implements IGeometryData {
    public static final int SECTION_METADATA_SIZE = 32;
    private final VoxyBuffer sectionMetadataBuffer;
    private final VoxyBuffer geometryBuffer;
    public final boolean isExternalGeometryBuffer;

    private final int maxSectionCount;
    private int currentSectionCount;

    public BasicSectionGeometryData(int maxSectionCount, GlBuffer geometryBuffer) {
        this(maxSectionCount, GlBufferView.of(geometryBuffer), true);
    }

    private BasicSectionGeometryData(int maxSectionCount, VoxyBuffer geometryBuffer, boolean external) {
        this.maxSectionCount = maxSectionCount;
        this.sectionMetadataBuffer = VoxyGpu.createBuffer((long) maxSectionCount * SECTION_METADATA_SIZE, "Voxy section metadata");
        if ((geometryBuffer.size() % 8) != 0) throw new IllegalStateException();
        this.geometryBuffer = geometryBuffer;
        this.isExternalGeometryBuffer = external;
    }

    public BasicSectionGeometryData(int maxSectionCount, long geometryCapacity) {
        this.isExternalGeometryBuffer = false;
        this.maxSectionCount = maxSectionCount;
        this.sectionMetadataBuffer = VoxyGpu.createBuffer((long) maxSectionCount * SECTION_METADATA_SIZE, "Voxy section metadata");
        if ((geometryCapacity % 8) != 0) throw new IllegalStateException();

        Logger.info("Creating and zeroing " + (geometryCapacity/(1024*1024)) + "MB geometry buffer");
        int flags = 0;
        if (VoxyBackend.isOpenGL() && Capabilities.INSTANCE.isNvidia && ThreadUtils.isWindows && Capabilities.INSTANCE.sparseBuffer) {
            flags = GL_SPARSE_STORAGE_BIT_ARB;
        }
        this.geometryBuffer = VoxyGpu.createBuffer(geometryCapacity, flags, "Voxy geometry");
    }

    private long sparseCommitment = 0;
    public void ensureAccessable(int maxElementAccess) {
        if (!VoxyBackend.isOpenGL()) return;
        long size = (Integer.toUnsignedLong(maxElementAccess)*8L+65535L)&~65535L;
        GlBuffer gl = this.geometryBuffer.glBuffer();
        if (gl.isSparse()) {
            if (this.sparseCommitment < size) {
                glBindBuffer(GL_ARRAY_BUFFER, gl.id);
                size += 65536L*1024;
                glBufferPageCommitmentARB(GL_ARRAY_BUFFER, this.sparseCommitment, size-this.sparseCommitment, true);
                glBindBuffer(GL_ARRAY_BUFFER, 0);
                this.sparseCommitment = size;
            }
        }
    }

    public VoxyBuffer getGeometryBuffer() { return this.geometryBuffer; }
    public VoxyBuffer getMetadataBuffer() { return this.sectionMetadataBuffer; }

    @Override public int getSectionCount() { return this.currentSectionCount; }
    public void setSectionCount(int count) { this.currentSectionCount = count; }
    public int getMaxSectionCount() { return this.maxSectionCount; }
    public long getGeometryCapacityBytes() { return this.geometryBuffer.size(); }

    @Override
    public void free() {
        this.sectionMetadataBuffer.close();
        if (!this.isExternalGeometryBuffer) this.geometryBuffer.close();
    }

    @Override public long getMaxCapacity() { return this.geometryBuffer.size(); }
}
