package me.cortex.voxy.client.core.rendering.hierachical;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import me.cortex.voxy.client.core.VoxyBackend;
import me.cortex.voxy.client.core.gl.GlBuffer;
import me.cortex.voxy.client.core.gl.shader.AutoBindingShader;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.gpu.GlBufferView;
import me.cortex.voxy.client.core.gpu.VoxyBuffer;
import me.cortex.voxy.client.core.gpu.VoxyCompute;
import me.cortex.voxy.client.core.gpu.VoxyGpu;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline;
import me.cortex.voxy.client.core.gpu.VoxyStaging;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline.Binding;
import me.cortex.voxy.client.core.gpu.VoxyComputePipeline.DescriptorType;
import me.cortex.voxy.client.core.rendering.util.PrintfDebugUtil;
import org.lwjgl.opengl.ARBDirectStateAccess;
import org.lwjgl.system.MemoryUtil;

import java.util.List;

import static org.lwjgl.opengl.GL30C.glBindBufferRange;
import static org.lwjgl.opengl.GL42C.glMemoryBarrier;
import static org.lwjgl.opengl.GL43C.*;

//Uses compute shaders to compute the last 256 rendered section (64x64 workgroup size maybe)
// done via warp level sort, then workgroup sort (shared memory), (/w sorting network)
// then use bubble sort (/w fast path going to middle or 2 subdivisions deep) the bubble it up
// can do incremental sorting pass aswell, so only scan and sort a rolling sector of sections
// (over a few frames to not cause lag, maybe)


//TODO : USE THIS IN HierarchicalOcclusionTraverser instead of other shit
public class NodeCleaner {
    //TODO: use batch_visibility_set to clear visibility data when nodes are removed!! (TODO: nodeManager will need to forward info to this)


    private static final int SORTING_WORKER_SIZE = 64;
    private static final int WORK_PER_THREAD = 8;
    static final int OUTPUT_COUNT = 256;


    private final AutoBindingShader sorterShader = VoxyBackend.isVulkan() ? null : Shader.makeAuto(PrintfDebugUtil.PRINTF_processor)
            .define("WORK_SIZE", SORTING_WORKER_SIZE)
            .define("ELEMS_PER_THREAD", WORK_PER_THREAD)
            .define("OUTPUT_SIZE", OUTPUT_COUNT)
            .define("VISIBILITY_BUFFER_BINDING", 1)
            .define("OUTPUT_BUFFER_BINDING", 2)
            .define("NODE_DATA_BINDING", 3)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/sort_visibility.comp")
            .compile();

    private final AutoBindingShader resultTransformerShader = VoxyBackend.isVulkan() ? null : Shader.makeAuto()
            .define("OUTPUT_SIZE", OUTPUT_COUNT)
            .define("MIN_ID_BUFFER_BINDING", 0)
            .define("NODE_BUFFER_BINDING", 1)
            .define("OUTPUT_BUFFER_BINDING", 2)
            .define("VISIBILITY_BUFFER_BINDING", 3)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/result_transformer.comp")
            .compile();

    private final AutoBindingShader batchClearShader = VoxyBackend.isVulkan() ? null : Shader.makeAuto()
            .define("VISIBILITY_BUFFER_BINDING", 0)
            .define("LIST_BUFFER_BINDING", 1)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/batch_visibility_set.comp")
            .compile();

    private final VoxyComputePipeline sorter = VoxyCompute.create(
            "voxy/sort_visibility", "lod/hierarchical/cleaner/sort_visibility.comp", "default", sorterShader,
            List.of(new Binding(1, DescriptorType.STORAGE_BUFFER),
                    new Binding(2, DescriptorType.STORAGE_BUFFER),
                    new Binding(3, DescriptorType.STORAGE_BUFFER)));

    private final VoxyComputePipeline resultTransformer = VoxyCompute.create(
            "voxy/result_transformer", "lod/hierarchical/cleaner/result_transformer.comp", "default", resultTransformerShader,
            List.of(new Binding(0, DescriptorType.STORAGE_BUFFER),
                    new Binding(1, DescriptorType.STORAGE_BUFFER),
                    new Binding(2, DescriptorType.STORAGE_BUFFER),
                    new Binding(3, DescriptorType.STORAGE_BUFFER)));

    private final VoxyComputePipeline batchClear = VoxyCompute.create(
            "voxy/batch_visibility_set", "lod/hierarchical/cleaner/batch_visibility_set.comp", "default", batchClearShader,
            List.of(new Binding(0, DescriptorType.STORAGE_BUFFER),
                    new Binding(1, DescriptorType.STORAGE_BUFFER)));


    final VoxyBuffer visibilityBuffer;
    private final VoxyBuffer outputBuffer = VoxyGpu.createBuffer(OUTPUT_COUNT*4L+OUTPUT_COUNT*8, "Voxy cleaner output");

    private final AsyncNodeManager nodeManager;
    int visibilityId = 0;


    public NodeCleaner(AsyncNodeManager nodeManager) {
        this.nodeManager = nodeManager;
        this.visibilityBuffer = VoxyGpu.createBuffer(nodeManager.maxNodeCount*4L, "Voxy visibility");
        this.visibilityBuffer.fill(-1);

        if (this.batchClearShader != null) {
            this.batchClearShader.ssbo("VISIBILITY_BUFFER_BINDING", this.visibilityBuffer.glBuffer());
        }

        if (this.sorterShader != null) {
            this.sorterShader
                    .ssbo("VISIBILITY_BUFFER_BINDING", this.visibilityBuffer.glBuffer())
                    .ssbo("OUTPUT_BUFFER_BINDING", this.outputBuffer.glBuffer());
        }

        /*
        this.nodeManager.setClear(new NodeManager.ICleaner() {
            @Override
            public void alloc(int id) {
                NodeCleaner.this.allocIds.add(id);
                NodeCleaner.this.freeIds.remove(id);
            }

            @Override
            public void move(int from, int to) {
                NodeCleaner.this.allocIds.remove(to);
                glCopyNamedBufferSubData(NodeCleaner.this.visibilityBuffer.glId(), NodeCleaner.this.visibilityBuffer.glId(), 4L*from, 4L*to, 4);
            }

            @Override
            public void free(int id) {
                NodeCleaner.this.freeIds.add(id);
                NodeCleaner.this.allocIds.remove(id);
            }
        });
         */
    }


    public void tick(VoxyBuffer nodeDataBuffer) {
        this.visibilityId++;
        if (this.shouldCleanGeometry()) {
            this.outputBuffer.fill(this.nodeManager.maxNodeCount - 2);//TODO: maybe dont set to zero??

            VoxyBuffer nodeData = nodeDataBuffer;
            VoxyBuffer out = this.outputBuffer;
            VoxyBuffer vis = this.visibilityBuffer;

            this.sorter.bind();
            this.sorter.bindBuffer(3, nodeData);

            //TODO: choose whether this is in nodeSpace or section/geometryId space
            //
            VoxyGpu.memoryBarrier();
            //This should (IN THEORY naturally align its self to the pow2 max boarder, if not... well undefined behavior is ok right?)
            this.sorter.dispatch((this.nodeManager.getCurrentMaxNodeId() + (SORTING_WORKER_SIZE*WORK_PER_THREAD) - 1) / (SORTING_WORKER_SIZE*WORK_PER_THREAD), 1, 1);

            this.resultTransformer.bind();
            this.resultTransformer.bindBufferRange(0, out, 0, 4 * OUTPUT_COUNT);
            this.resultTransformer.bindBuffer(1, nodeData);
            this.resultTransformer.bindBufferRange(2, out, 4 * OUTPUT_COUNT, 8 * OUTPUT_COUNT);
            this.resultTransformer.bindBuffer(3, vis);
            this.resultTransformer.uniform1ui(0, this.visibilityId);

            VoxyGpu.memoryBarrier();
            this.resultTransformer.dispatch(1, 1, 1);
            VoxyGpu.memoryBarrier();

            VoxyStaging.instance().download(this.outputBuffer, 4 * OUTPUT_COUNT, 8 * OUTPUT_COUNT,
                    (addr, size) -> this.nodeManager.submitRemoveBatch(
                        me.cortex.voxy.common.util.MemoryBuffer.createUntrackedUnfreeableRawFrom(addr, size).copy())
            );
        }
    }

    private boolean shouldCleanGeometry() {
        if (false) {
            //If used more than 75% of geometry buffer
            long used = this.nodeManager.getUsedGeometryCapacity();
            return 3 < ((double) used) / ((double) (this.nodeManager.getGeometryCapacity() - used));
        } else {
            long remaining = this.nodeManager.getGeometryCapacity() - this.nodeManager.getUsedGeometryCapacity();
            return remaining < 256_000_000;//If less than 256 mb free memory
        }
    }

    public void updateIds(IntOpenHashSet collection) {
        if (!collection.isEmpty()) {
            int count = collection.size();
            VoxyStaging staging = VoxyStaging.instance();
            long addr = staging.rawUploadAddress(count*4);//Internally does upsizing alignement

            long ptr = staging.uploadBaseAddress() + addr;
            var iter = collection.iterator();
            while (iter.hasNext()) {
                MemoryUtil.memPutInt(ptr, iter.nextInt()); ptr+=4;
            }
            staging.commit();

            this.batchClear.bind();
            this.batchClear.bindBufferRange(1, staging.uploadBuffer(), addr, VoxyStaging.alignUpAlloc(count*4));
            this.batchClear.uniform1ui(0, count);
            this.batchClear.uniform1ui(1, this.visibilityId);
            VoxyGpu.memoryBarrier();
            this.batchClear.dispatch((count+127)/128, 1, 1);
            VoxyGpu.memoryBarrier();
        }
    }

    private void dumpDebugData() {
        int[] outData = new int[OUTPUT_COUNT*3];
        ARBDirectStateAccess.glGetNamedBufferSubData(this.outputBuffer.glId(), 0, outData);
        for(int i =0;i < OUTPUT_COUNT; i++) {
            System.out.println(outData[i]);
        }
        /*
        System.out.println("---------------\n");
        for(int i =0;i < OUTPUT_COUNT; i++) {
            System.out.println(data[i*2+OUTPUT_COUNT]+", "+data[i*2+OUTPUT_COUNT+1]);
        }*/
        int[] visData = new int[(int) (this.visibilityBuffer.size()/4)];
        ARBDirectStateAccess.glGetNamedBufferSubData(this.visibilityBuffer.glId(), 0, visData);
        int a = 0;
    }

    public void free() {
        this.sorter.close();
        this.visibilityBuffer.close();
        this.outputBuffer.close();
        this.batchClear.close();
        this.resultTransformer.close();
    }
}
