package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.GpuFormat;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;

import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_DST;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_COPY_SRC;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_HINT_CLIENT_STORAGE;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDEX;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_INDIRECT_PARAMETERS;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_READ;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_MAP_WRITE;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM;
import static com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_VERTEX;

/**
 * Maps Voxy's existing OpenGL resource flags to RenderPearl equivalents.
 */
public final class VoxyFormats {
    private VoxyFormats() {}

    public static GpuFormat toPearl(int glFormat) {
        return switch (glFormat) {
            case GL11.GL_RGBA8 -> GpuFormat.RGBA8_UNORM;
            case GL31C.GL_R8UI -> GpuFormat.R8_UINT;
            case GL31C.GL_RG16UI -> GpuFormat.RG16_UINT;
            case GL31C.GL_R32UI -> GpuFormat.R32_UINT;
            case GL30C.GL_R32F -> GpuFormat.R32_FLOAT;
            case GL30C.GL_RG16F -> GpuFormat.RG16_FLOAT;
            case GL30.GL_RG16 -> GpuFormat.RG16_UNORM;
            case GL30.GL_DEPTH_COMPONENT24, GL30.GL_DEPTH_COMPONENT32, GL30C.GL_DEPTH_COMPONENT32F -> GpuFormat.D32_FLOAT;
            case GL30.GL_DEPTH24_STENCIL8 -> GpuFormat.D24_UNORM_S8_UINT;
            case GL30C.GL_DEPTH32F_STENCIL8 -> GpuFormat.D32_FLOAT_S8_UINT;
            default -> throw new IllegalArgumentException("Unsupported GL format for RenderPearl: " + glFormat);
        };
    }

    public static int bufferUsage(int glFlags) {
        // Voxy uses buffers as SSBOs, uniforms, vertex/index data and indirect
        // draw sources. RenderPearl requires all intended usages up front.
        int usage = USAGE_COPY_DST | USAGE_COPY_SRC | USAGE_UNIFORM
            | USAGE_VERTEX | USAGE_INDEX | USAGE_INDIRECT_PARAMETERS;
        if ((glFlags & GL30C.GL_MAP_READ_BIT) != 0) usage |= USAGE_MAP_READ;
        if ((glFlags & GL30C.GL_MAP_WRITE_BIT) != 0) usage |= USAGE_MAP_WRITE;
        if ((glFlags & GL44.GL_CLIENT_STORAGE_BIT) != 0) usage |= USAGE_HINT_CLIENT_STORAGE;
        return usage;
    }

    public static int textureUsage() {
        return com.mojang.renderpearl.api.textures.GpuTexture.USAGE_COPY_DST
            | com.mojang.renderpearl.api.textures.GpuTexture.USAGE_COPY_SRC
            | com.mojang.renderpearl.api.textures.GpuTexture.USAGE_TEXTURE_BINDING
            | com.mojang.renderpearl.api.textures.GpuTexture.USAGE_RENDER_ATTACHMENT;
    }
}
