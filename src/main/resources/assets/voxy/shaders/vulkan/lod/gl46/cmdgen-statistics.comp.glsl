#version 460 core
#extension GL_ARB_gpu_shader_int64 : enable

layout(local_size_x = 128) in;

#define DRAW_BUFFER_BINDING 1
#define DRAW_COUNT_BUFFER_BINDING 2
#define SECTION_METADATA_BUFFER_BINDING 3
#define VISIBILITY_BUFFER_BINDING 4
#define INDIRECT_SECTION_LOOKUP_BINDING 5
#define POSITION_SCRATCH_BINDING 6
#define POSITION_SCRATCH_ACCESS writeonly

#ifndef _POS_UTIL_DECL
#define _POS_UTIL_DECL

uint getLoDLevel(uvec2 packedPos) {
    return packedPos.x>>28;
}

ivec3 getLoDPosition(uvec2 packedPos) {
    int y = ((int(packedPos.x)<<4)>>24);
    int x = (int(packedPos.y)<<4)>>8;
    int z = int((packedPos.x&((1u<<20)-1))<<4);
    z |= int(packedPos.y>>28);
    z <<= 8;
    z >>= 8;
    return ivec3(x,y,z);
}

#endif
/*
struct SectionMeta {
    uint posA;
    uint posB;
    uint AABB;
    uint ptr;
    uint cntA;
    uint cntB;
    uint cntC;
    uint cntD;
};
*/
struct SectionMeta {
    uvec4 a;
    uvec4 b;
};

uvec2 extractRawPos(SectionMeta section) {
    return section.a.xy;
}

uint extractDetail(SectionMeta section) {
    return getLoDLevel(section.a.xy);
}

ivec3 extractPosition(SectionMeta section) {
    return getLoDPosition(section.a.xy);
}

uint extractQuadStart(SectionMeta meta) {
    return meta.a.w;
}

ivec3 extractAABBOffset(SectionMeta meta) {
    return (ivec3(meta.a.z)>>ivec3(0,5,10))&31;
}

ivec3 extractAABBSize(SectionMeta meta) {
    return ((ivec3(meta.a.z)>>ivec3(15,20,25))&31)+1;//The size is + 1 cause its always at least 1x1x1
}
layout(binding = 0, std140) uniform SceneUniform {
    mat4 MVP;
    ivec3 baseSectionPos;
    uint frameId;
    vec3 cameraSubPos;
};

//TODO: see if making the stride 2*4*4 bytes or something cause you get that 16 byte write
struct DrawCommand {
    uint  count;
    uint  instanceCount;
    uint  firstIndex;
    int  baseVertex;
    uint  baseInstance;
};


#ifdef BLOCK_MODEL_TEXTURE_BINDING
layout(binding = BLOCK_MODEL_TEXTURE_BINDING) uniform sampler2D blockModelAtlas;
#endif


#ifndef Quad
#define Quad ivec2
#endif
#ifdef QUAD_BUFFER_BINDING
layout(binding = QUAD_BUFFER_BINDING, std430) readonly restrict buffer QuadBuffer {
    Quad quadData[];
};
#endif

#ifdef DRAW_BUFFER_BINDING
layout(binding = DRAW_BUFFER_BINDING, std430) writeonly restrict buffer DrawBuffer {
    DrawCommand cmdBuffer[];
};
#endif

#ifdef DRAW_COUNT_BUFFER_BINDING
layout(binding = DRAW_COUNT_BUFFER_BINDING, std430) restrict buffer DrawCommandCountBuffer {
    uint cmdGenDispatchX;
    uint cmdGenDispatchY;
    uint cmdGenDispatchZ;

    uint opaqueDrawCount;
    uint translucentDrawCount;
    uint temporalOpaqueDrawCount;

    DrawCommand cullDrawIndirectCommand;
};
#endif

#ifdef SECTION_METADATA_BUFFER_BINDING
layout(binding = SECTION_METADATA_BUFFER_BINDING, std430) readonly restrict buffer SectionBuffer {
    SectionMeta sectionData[];
};
#endif

#ifdef INDIRECT_SECTION_LOOKUP_BINDING
layout(binding = INDIRECT_SECTION_LOOKUP_BINDING, std430) readonly restrict buffer IndirectSectionLookupBuffer {
    uint sectionCount;
    uint indirectLookup[];
};
#endif

#ifndef VISIBILITY_ACCESS
#define VISIBILITY_ACCESS readonly
#endif
#ifdef VISIBILITY_BUFFER_BINDING
layout(binding = VISIBILITY_BUFFER_BINDING, std430) VISIBILITY_ACCESS restrict buffer VisibilityBuffer {
    uint visibilityData[];
};
#endif

#ifdef MODEL_BUFFER_BINDING
layout(binding = MODEL_BUFFER_BINDING, std430) readonly restrict buffer ModelBuffer {
    BlockModel modelData[];
};
#endif

#ifdef MODEL_COLOUR_BUFFER_BINDING
layout(binding = MODEL_COLOUR_BUFFER_BINDING, std430) readonly restrict buffer ModelColourBuffer {
    uint colourData[];
};
#endif

#ifdef POSITION_SCRATCH_BINDING
#ifndef POSITION_SCRATCH_ACCESS
#define POSITION_SCRATCH_ACCESS readonly
#endif
layout(binding = POSITION_SCRATCH_BINDING, std430) POSITION_SCRATCH_ACCESS restrict buffer PositionScratchBuffer {
    uvec2 positionBuffer[];
};
#endif


//https://github.com/KhronosGroup/GLSL/blob/master/extensions/ext/GL_EXT_shader_16bit_storage.txt
// adds support for uint8_t which can use for compact visibility buffer


#ifdef HAS_STATISTICS
layout(binding = STATISTICS_BUFFER_BINDING, std430) restrict buffer statisticsBuffer {
    uint visibleSectionCounts[5];
    uint quadCounts[5];
};
#endif

/*
    uint  count;
    uint  instanceCount;
    uint  firstIndex;
    int  baseVertex;
    uint  baseInstance;
    */

layout(binding = TRANSLUCENT_DISTANCE_BUFFER_BINDING, std430) restrict buffer TranslucentCommandCount {
    uint[] translucentCommandData;
};

//Note: if i want reverse indexing i need to use the index buffer offset to offset
void writeCmd(uint idx, uint instance, uint offset, uint quadCount) {
    DrawCommand cmd;
    cmd.count = quadCount * 6;
    cmd.instanceCount = 1;
    cmd.firstIndex = 0;
    cmd.baseVertex = int(offset)<<2;
    cmd.baseInstance = instance;
    cmdBuffer[idx] = cmd;
}

void main() {
    if (gl_GlobalInvocationID.x >= sectionCount) {
        return;
    }
    uint sectionId = indirectLookup[gl_GlobalInvocationID.x];
    SectionMeta meta = sectionData[sectionId];
    uint detail = extractDetail(meta);
    ivec3 ipos = extractPosition(meta);

    vec3 cornerPos = vec3(((ipos<<detail)-baseSectionPos)<<5)-cameraSubPos;


    uint dat = visibilityData[sectionId];

    //if the section was visible this frame
    bool shouldRender = (dat&0x7fffffffu) == frameId;
    bool renderTemporally = (dat&0x80000000u)==0;// means, if it was not visible last frame



    if (shouldRender) {

        #ifdef HAS_STATISTICS
        atomicAdd(visibleSectionCounts[detail], 1);
        #endif

        uint ptr = extractQuadStart(meta);
        ivec3 relative = ipos-(baseSectionPos>>detail);
        uint drawId = gl_GlobalInvocationID.x;

        positionBuffer[drawId] = extractRawPos(meta);
        uvec4 counts = meta.b;

        //TODO implicit command merging
        uint msk = 0;
        msk |= uint(((counts.y      &0xFFFFu)!=0) && (relative.y>-1))<<0;
        msk |= uint((((counts.y>>16)&0xFFFFu)!=0) && (relative.y<1 ))<<1;
        msk |= uint(((counts.z      &0xFFFFu)!=0) && (relative.z>-1))<<2;
        msk |= uint((((counts.z>>16)&0xFFFFu)!=0) && (relative.z<1 ))<<3;
        msk |= uint(((counts.w      &0xFFFFu)!=0) && (relative.x>-1))<<4;
        msk |= uint((((counts.w>>16)&0xFFFFu)!=0) && (relative.x<1 ))<<5;

        msk |= uint(((counts.x>>16)&0xFFFFu)!=0)<<6;


        uint cmdCnt = bitCount(msk);
        uint cmdPtr = atomicAdd(opaqueDrawCount, cmdCnt);

        uint tCmdPtr = 0;
        if (renderTemporally) {
            tCmdPtr = atomicAdd(temporalOpaqueDrawCount, cmdCnt) + TEMPORAL_OFFSET;
        }

        //TODO: make totalQuads also have temporal amount
        #ifdef HAS_STATISTICS
        uint totalQuads = 0;
        #endif

        uint count = 0;
        //Translucency
        count = counts.x&0xFFFFu;
        if (count != 0) {
            uint tp = atomicAdd(translucentDrawCount, 1)+TRANSLUCENT_WRITE_BASE;
            translucentCommandData[tp] = drawId;
            uvec3 absRel = abs(relative);
            uint distToCamera = (absRel.x+absRel.y+absRel.z)<<detail;
            //The -1 is because we want 0 to TRANSLUCENT_WRITE_BASE, exclusive of ending, not inclusive (0->1023)
            distToCamera = (TRANSLUCENT_WRITE_BASE-1)-min(distToCamera, (TRANSLUCENT_WRITE_BASE-1));
            atomicAdd(translucentCommandData[distToCamera], 1);
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //Double sided quads
        count = (counts.x>>16)&0xFFFFu;
        if (count != 0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //Down
        count = (counts.y)&0xFFFFu;
        if (((msk&(1u<<0))!=0)) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //Up
        count = (counts.y>>16)&0xFFFFu;
        if ((msk&(1u<<1))!=0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //North
        count = (counts.z)&0xFFFFu;
        if ((msk&(1u<<2))!=0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //South
        count = (counts.z>>16)&0xFFFFu;
        if ((msk&(1u<<3))!=0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //West
        count = (counts.w)&0xFFFFu;
        if ((msk&(1u<<4))!=0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        //East
        count = (counts.w>>16)&0xFFFFu;
        if ((msk&(1u<<5))!=0) {
            writeCmd(cmdPtr++, drawId, ptr, count);
            if (renderTemporally) {
                writeCmd(tCmdPtr++, drawId, ptr, count);
            }
            #ifdef HAS_STATISTICS
            totalQuads += count;
            #endif
        }
        ptr += count;

        #ifdef HAS_STATISTICS
        atomicAdd(quadCounts[detail], totalQuads);
        #endif
    }
}
