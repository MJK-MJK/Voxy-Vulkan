package me.cortex.voxy.client.core.rendering.hierachical;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import me.cortex.voxy.client.RenderStatistics;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.client.core.AbstractRenderPipeline;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.gl.shader.AutoBindingShader;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderLoader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.gpu.GlBufferView;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyCompute;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxySampler;
import me.cortex.voxy.client.core.gpu.VoxyStaging;
import me.cortex.voxy.client.core.gpu.VoxyTextureView;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline.Binding;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline.DescriptorType;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.building.RenderGenerationService;
import me.cortex.voxy.client.core.rendering.util.DownloadStream;
import me.cortex.voxy.client.core.rendering.util.PrintfDebugUtil;
import me.cortex.voxy.client.core.rendering.util.UploadStream;
import me.cortex.voxy.common.Logger;
import me.cortex.voxy.common.util.MemoryBuffer;
import me.cortex.voxy.common.world.WorldEngine;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;

import static me.cortex.voxy.client.core.rendering.util.PrintfDebugUtil.PRINTF_processor;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_UNPACK_IMAGE_HEIGHT;
import static org.lwjgl.opengl.GL12.GL_UNPACK_SKIP_IMAGES;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL30C.GL_RED_INTEGER;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BARRIER_BIT;
import static org.lwjgl.opengl.GL45.*;

// TODO: swap to persistent gpu threads instead of dispatching MAX_ITERATIONS of compute layers
public class HierarchicalOcclusionTraverser {
    public static final boolean HIERARCHICAL_SHADER_DEBUG = System.getProperty("voxy.hierarchicalShaderDebug", "false").equals("true");

    public static final int MAX_REQUEST_QUEUE_SIZE = 50;
    public static final int MAX_QUEUE_SIZE = 200_000;


    private static final int MAX_ITERATIONS = WorldEngine.MAX_LOD_LAYER+1;
    private static final int LOCAL_WORK_SIZE_BITS = 5;

    private final AsyncNodeManager nodeManager;
    private final NodeCleaner nodeCleaner;
    private final RenderGenerationService meshGen;

    private final VoxyBuffer requestBuffer;

    private final VoxyBuffer nodeBuffer;
    private final VoxyBuffer uniformBuffer = VoxyGpu.createBuffer(1024, "Voxy traversal uniforms");
    private final VoxyBuffer statisticsBuffer = VoxyGpu.createBuffer(1024, "Voxy traversal statistics");


    private int topNodeCount;
    private final Int2IntOpenHashMap topNode2idxMapping = new Int2IntOpenHashMap();//Used to store mapping from TLN to array index
    private final int[] idx2topNodeMapping = new int[MAX_QUEUE_SIZE];//Used to map idx to TLN id
    private final VoxyBuffer topNodeIds = VoxyGpu.createBuffer(MAX_QUEUE_SIZE*4L, "Voxy top-level nodes");
    private final VoxyBuffer queueMetaBuffer = VoxyGpu.createBuffer(4L*4*MAX_ITERATIONS, "Voxy traversal queue meta");
    private final VoxyBuffer scratchQueueA = VoxyGpu.createBuffer(MAX_QUEUE_SIZE*4L, "Voxy traversal scratch A");
    private final VoxyBuffer scratchQueueB = VoxyGpu.createBuffer(MAX_QUEUE_SIZE*4L, "Voxy traversal scratch B");

    private static final int HIZ_BINDING = 0;
    private static int BINDING_COUNTER = 1;
    private static final int SCENE_UNIFORM_BINDING = BINDING_COUNTER++;
    private static final int REQUEST_QUEUE_BINDING = BINDING_COUNTER++;
    private static final int RENDER_QUEUE_BINDING = BINDING_COUNTER++;
    private static final int NODE_DATA_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_INDEX_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_META_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_SOURCE_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_SINK_BINDING = BINDING_COUNTER++;
    private static final int RENDER_TRACKER_BINDING = BINDING_COUNTER++;
    private static final int STATISTICS_BUFFER_BINDING = BINDING_COUNTER++;

    private final VoxySampler hizSampler = VoxyGpu.createSampler(false, false, 1);

    private VoxyComputePipeline traversal;

    private AbstractRenderPipeline pipeline;//Used to bind shader taa uniforms

    public HierarchicalOcclusionTraverser(AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, RenderGenerationService meshGen) {
        this.nodeCleaner = nodeCleaner;
        this.nodeManager = nodeManager;
        this.meshGen = meshGen;
        this.requestBuffer = VoxyGpu.createBuffer(MAX_REQUEST_QUEUE_SIZE*8L+8, "Voxy traversal requests");
        this.nodeBuffer = VoxyGpu.createBuffer(nodeManager.maxNodeCount*16L, "Voxy node data");
        this.nodeBuffer.fill(-1);
        this.uniformBuffer.zero();
        this.statisticsBuffer.zero();
        this.topNodeIds.zero();
        this.queueMetaBuffer.zero();
        this.scratchQueueA.zero();
        this.scratchQueueB.zero();

        this.topNode2idxMapping.defaultReturnValue(-1);
        this.nodeManager.setTLNAddRemoveCallbacks(this::addTLN, this::remTLN);
    }

    public void lateStageCompile(AbstractRenderPipeline pipeline) {
        String taa = pipeline.taaFunction("getTAA");
        var scr = ShaderLoader.parse("voxy:lod/hierarchical/traversal_dev.comp");
        if (taa != null) {
            scr += "\n\n\n" + taa;
            this.pipeline = pipeline;
        }
        AutoBindingShader traversalShader = null;
        if (VoxyBackend.isOpenGL()) {
            traversalShader = Shader.makeAuto(PRINTF_processor)
                .apply(pipeline.properties::apply)
                .defineIf("DEBUG", HIERARCHICAL_SHADER_DEBUG)
                .define("MAX_ITERATIONS", MAX_ITERATIONS)
                .define("LOCAL_SIZE_BITS", LOCAL_WORK_SIZE_BITS)
                .define("MAX_REQUEST_QUEUE_SIZE", MAX_REQUEST_QUEUE_SIZE)

                .define("HIZ_BINDING", 0)

                .define("SCENE_UNIFORM_BINDING", SCENE_UNIFORM_BINDING)
                .define("REQUEST_QUEUE_BINDING", REQUEST_QUEUE_BINDING)
                .define("RENDER_QUEUE_BINDING", RENDER_QUEUE_BINDING)
                .define("NODE_DATA_BINDING", NODE_DATA_BINDING)

                .define("NODE_QUEUE_INDEX_BINDING", NODE_QUEUE_INDEX_BINDING)
                .define("NODE_QUEUE_META_BINDING", NODE_QUEUE_META_BINDING)
                .define("NODE_QUEUE_SOURCE_BINDING", NODE_QUEUE_SOURCE_BINDING)
                .define("NODE_QUEUE_SINK_BINDING", NODE_QUEUE_SINK_BINDING)

                .define("RENDER_TRACKER_BINDING", RENDER_TRACKER_BINDING)

                .defineIf("HAS_STATISTICS", RenderStatistics.enabled)
                .defineIf("STATISTICS_BUFFER_BINDING", RenderStatistics.enabled, STATISTICS_BUFFER_BINDING)

                .defineIf("TAA", taa != null)

                .addSource(ShaderType.COMPUTE, scr)
                .compile();

            // Keep the original static bindings alive on the GL AutoBindingShader.
            traversalShader
                    .ubo("SCENE_UNIFORM_BINDING", this.uniformBuffer.glBuffer())
                    .ssbo("REQUEST_QUEUE_BINDING", this.requestBuffer.glBuffer())
                    .ssbo("NODE_DATA_BINDING", this.nodeBuffer.glBuffer())
                    .ssbo("NODE_QUEUE_META_BINDING", this.queueMetaBuffer.glBuffer())
                    .ssbo("RENDER_TRACKER_BINDING", this.nodeCleaner.visibilityBuffer.glBuffer())
                    .ssboIf("STATISTICS_BUFFER_BINDING", this.statisticsBuffer.glBuffer());
        }

        // Select the precompiled SPIR-V variant matching the runtime defines.
        String variant = "default";
        if (RenderStatistics.enabled) variant = "statistics";
        else if (HIERARCHICAL_SHADER_DEBUG) variant = "debug";
        else if (taa != null) variant = "taa";

        var bindings = new java.util.ArrayList<Binding>();
        bindings.add(new Binding(HIZ_BINDING, DescriptorType.COMBINED_IMAGE_SAMPLER));
        bindings.add(new Binding(SCENE_UNIFORM_BINDING, DescriptorType.UNIFORM_BUFFER));
        bindings.add(new Binding(REQUEST_QUEUE_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(RENDER_QUEUE_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(NODE_DATA_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(NODE_QUEUE_META_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(NODE_QUEUE_SOURCE_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(NODE_QUEUE_SINK_BINDING, DescriptorType.STORAGE_BUFFER));
        bindings.add(new Binding(RENDER_TRACKER_BINDING, DescriptorType.STORAGE_BUFFER));
        if (RenderStatistics.enabled) {
            bindings.add(new Binding(STATISTICS_BUFFER_BINDING, DescriptorType.STORAGE_BUFFER));
        }

        this.traversal = VoxyCompute.create(
            "voxy/traversal", "lod/hierarchical/traversal_dev.comp", variant,
            traversalShader, bindings);
    }

    private void addTLN(int id) {
        int aid = this.topNodeCount++;//Increment buffer
        if (this.topNodeCount > this.topNodeIds.size()/4) {
            throw new IllegalStateException("Top level node count greater than capacity");
        }

        //Add the new top level node to the queue
        this.topNodeIds.clearUInt(aid * 4L, id);

        if (this.topNode2idxMapping.put(id, aid) != -1) {
            throw new IllegalStateException();
        }
        this.idx2topNodeMapping[aid] = id;
    }

    private void remTLN(int id) {
        //Remove id
        int idx = this.topNode2idxMapping.remove(id);
        //Decrement count
        this.topNodeCount--;
        if (idx == -1) {
            throw new IllegalStateException();
        }

        //Count has already been decremented so is an exact match
        //If we are at the end of the array we dont need to do anything
        if (idx == this.topNodeCount) {
            return;
        }

        //Move the entry at the end to the current index
        int endTLNId = this.idx2topNodeMapping[this.topNodeCount];
        this.idx2topNodeMapping[idx] = endTLNId;//Set the old to the new
        if (this.topNode2idxMapping.put(endTLNId, idx) == -1)
            throw new IllegalStateException();

        //Move it server side, from end to new idx
        this.topNodeIds.clearUInt(idx * 4L, endTLNId);
    }

    private static void setFrustum(Viewport<?> viewport, long ptr) {
        for (int i = 0; i < 6; i++) {
            var plane = viewport.frustumPlanes[i];
            plane.getToAddress(ptr); ptr += 4*4;
        }
    }

    private void uploadUniform(Viewport<?> viewport) {
        long ptr = VoxyStaging.instance().upload(this.uniformBuffer, 0, 1024);

        viewport.MVP.getToAddress(ptr); ptr += 4*4*4;

        viewport.section.getToAddress(ptr); ptr += 4*3;

        //MemoryUtil.memPutFloat(ptr, viewport.width); ptr += 4;
        MemoryUtil.memPutInt(ptr, viewport.hiZBuffer.getPackedLevels()); ptr += 4;

        viewport.innerTranslation.getToAddress(ptr); ptr += 4*3;

        //MemoryUtil.memPutFloat(ptr, viewport.height); ptr += 4;

        final float screenspaceAreaDecreasingSize = VoxyConfig.CONFIG.subDivisionSize*VoxyConfig.CONFIG.subDivisionSize;
        //Screen space size for descending
        MemoryUtil.memPutFloat(ptr, (float) (screenspaceAreaDecreasingSize) /(viewport.width*viewport.height)); ptr += 4;

        setFrustum(viewport, ptr); ptr += 4*4*6;

        MemoryUtil.memPutInt(ptr, (int) (viewport.getRenderList().size()/4-1)); ptr += 4;

        //VisibilityId
        MemoryUtil.memPutInt(ptr, this.nodeCleaner.visibilityId); ptr += 4;

        {
            final double TARGET_COUNT = 4000;//TODO: make this configurable, or at least dynamically computed based on throughput rate of mesh gen
            double iFillness = Math.max(0, (TARGET_COUNT - this.meshGen.getTaskCount()) / TARGET_COUNT);
            iFillness = Math.pow(iFillness, 2);
            final int requestSize = (int) Math.ceil(iFillness * MAX_REQUEST_QUEUE_SIZE);
            MemoryUtil.memPutInt(ptr, Math.max(0, Math.min(MAX_REQUEST_QUEUE_SIZE, requestSize)));ptr += 4;
        }

        //Put the render distance here so that it can generate a correct circle, TODO: make it not top level section sized
        MemoryUtil.memPutFloat(ptr, (float) Math.pow(VoxyConfig.CONFIG.sectionRenderDistance*16*32,2));ptr += 4;


    }

    private void bindings(Viewport<?> viewport) {
        this.traversal.bindTexture(HIZ_BINDING, viewport.hiZBuffer.getHizTextureView(), this.hizSampler);
        this.traversal.bindBuffer(RENDER_QUEUE_BINDING, viewport.getRenderList());
    }

    public void doTraversal(Viewport<?> viewport) {
        this.uploadUniform(viewport);
        //UploadStream.INSTANCE.commit(); //Done inside traversal

        this.traversal.bind();
        this.bindings(viewport);

        //Bind shader uniforms for taa if we have a pipeline
        if (this.pipeline != null) this.pipeline.bindUniforms();

        if (RenderStatistics.enabled) {
            this.statisticsBuffer.zero();
        }

        //Clear the render output counter
        viewport.getRenderList().clearUInt(0, 0);

        //Traverse
        this.traverseInternal();

        this.downloadResetRequestQueue();

        if (RenderStatistics.enabled) {
            VoxyStaging.instance().download(this.statisticsBuffer, (addr, size) -> {
                for (int i = 0; i < MAX_ITERATIONS; i++) {
                    RenderStatistics.hierarchicalTraversalCounts[i] = MemoryUtil.memGetInt(addr+i*4L);
                }

                for (int i = 0; i < MAX_ITERATIONS; i++) {
                    RenderStatistics.hierarchicalRenderSections[i] = MemoryUtil.memGetInt(addr+MAX_ITERATIONS*4L+i*4L);
                }
            });
        }

    }

    private void traverseInternal() {
        int firstDispatchSize = (this.topNodeCount+(1<<LOCAL_WORK_SIZE_BITS)-1)>>LOCAL_WORK_SIZE_BITS;
        /*
        //prime the queue Todo: maybe move after the traversal? cause then it is more efficient work since it doesnt need to wait for this before starting?
        glClearNamedBufferData(this.queueMetaBuffer.id, GL_RGBA32UI, GL_RGBA, GL_UNSIGNED_INT, new int[]{0,1,1,0});//Prime the metadata buffer, which also contains

        //Set the first entry
        glClearNamedBufferSubData(this.queueMetaBuffer.id, GL_RGBA32UI, 0, 16, GL_RGBA, GL_UNSIGNED_INT, new int[]{firstDispatchSize,1,1,initialQueueSize});
         */
        VoxyStaging staging = VoxyStaging.instance();
        VoxyBuffer queueMeta = this.queueMetaBuffer;
        VoxyBuffer topNodeIds = this.topNodeIds;
        VoxyBuffer scratchA = this.scratchQueueA;
        VoxyBuffer scratchB = this.scratchQueueB;
        VoxyBuffer dispatchIndirect = queueMeta;
        {//TODO:FIXME: THIS IS BULLSHIT BY INTEL need to fix the clearing
            long ptr = staging.upload(queueMeta, 0, 16*MAX_ITERATIONS);
            MemoryUtil.memPutInt(ptr +  0, firstDispatchSize);
            MemoryUtil.memPutInt(ptr +  4, 1);
            MemoryUtil.memPutInt(ptr +  8, 1);
            MemoryUtil.memPutInt(ptr + 12, this.topNodeCount);
            for (int i = 1; i < MAX_ITERATIONS; i++) {
                MemoryUtil.memPutInt(ptr + (i*16)+ 0, 0);
                MemoryUtil.memPutInt(ptr + (i*16)+ 4, 1);
                MemoryUtil.memPutInt(ptr + (i*16)+ 8, 1);
                MemoryUtil.memPutInt(ptr + (i*16)+12, 0);
            }
            staging.commit();
        }

        //Execute first iteration
        setQueueIndex(0);

        //Use the top node id buffer
        this.traversal.bindBuffer(NODE_QUEUE_SOURCE_BINDING, topNodeIds);
        this.traversal.bindBuffer(NODE_QUEUE_SINK_BINDING, scratchB);

        //Dont need to use indirect to dispatch the first iteration
        VoxyGpu.memoryBarrier();
        if (firstDispatchSize!=0) {
            //for some reason amd driver loves spitting out errors when its 0 (even tho it should just ignore it afak) so we do it ourselves
            this.traversal.dispatch(firstDispatchSize, 1,1);
        }
        VoxyGpu.memoryBarrier();

        //Dispatch max iterations
        for (int iter = 1; iter < MAX_ITERATIONS; iter++) {
            setQueueIndex(iter);

            //Flipflop buffers
            this.traversal.bindBuffer(NODE_QUEUE_SOURCE_BINDING, ((iter & 1) == 0 ? scratchA : scratchB));
            this.traversal.bindBuffer(NODE_QUEUE_SINK_BINDING, ((iter & 1) == 0 ? scratchB : scratchA));

            VoxyGpu.memoryBarrier();

            //Dispatch and barrier
            this.traversal.dispatchIndirect(dispatchIndirect, iter * 4 * 4);
        }

        VoxyGpu.memoryBarrier();
    }


    private void downloadResetRequestQueue() {
        VoxyGpu.memoryBarrier();
        VoxyStaging.instance().download(this.requestBuffer, this::forwardDownloadResult);
        this.requestBuffer.clearUInt(0, 0);
    }

    private void forwardDownloadResult(long ptr, long size) {
        int count = MemoryUtil.memGetInt(ptr);ptr += 8;//its 8 since we need to skip the second value (which is empty)
        if (count < 0 || count > 50000) {
            Logger.error(new IllegalStateException("Count unexpected extreme value: " + count + " things may get weird"));
            return;
        }
        if (count > (this.requestBuffer.size()>>3)-1) {
            //This should not break the synchonization between gpu and cpu as in the traversal shader is
            // `if (atomRes < REQUEST_QUEUE_SIZE) {` which forcefully clamps to the request size

            //Logger.warn("Count over max buffer size, clamping, got count: " + count + ".");

            count = (int) ((this.requestBuffer.size()>>3)-1);

        }
        //if (count > REQUEST_QUEUE_SIZE) {
        //    Logger.warn("Count larger than 'maxRequestCount', overflow captured. Overflowed by " + (count-REQUEST_QUEUE_SIZE));
        //}
        if (count != 0) {
            var buffer = new MemoryBuffer(count*8L+8).cpyFrom(ptr-8);
            //Write back the exact count into the new memory buffer (not the download stream buffer)
            MemoryUtil.memPutInt(buffer.address, count);
            this.nodeManager.submitRequestBatch(buffer);// the -8 is because we incremented it by 8
        }
    }

    public VoxyBuffer getNodeBuffer() {
        return this.nodeBuffer;
    }

    public void free() {
        if (this.traversal != null) this.traversal.close();
        this.requestBuffer.close();
        this.nodeBuffer.close();
        this.uniformBuffer.close();
        this.statisticsBuffer.close();
        this.queueMetaBuffer.close();
        this.topNodeIds.close();
        this.scratchQueueA.close();
        this.scratchQueueB.close();
        this.hizSampler.close();
    }

    private static final long SCRATCH = MemoryUtil.nmemAlloc(32);//32 bytes of scratch memory

    private void setQueueIndex(int index) {
        if (VoxyBackend.isVulkan()) {
            ByteBuffer data = ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder());
            data.putInt(index).flip();
            this.traversal.pushConstants(data);
        } else {
            this.traversal.uniform1ui(NODE_QUEUE_INDEX_BINDING, index);
        }
    }

    public void addDebug(List<String> debug) {
        //Conditionally add debug
        if (this.topNodeCount>this.idx2topNodeMapping.length/2) {
            debug.add("TLN#: " + this.topNodeCount);
        }
    }
}
