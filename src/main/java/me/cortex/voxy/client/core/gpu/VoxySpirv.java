package me.cortex.voxy.client.core.gpu;

import me.cortex.voxy.common.Logger;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Loads the SPIR-V produced by {@code tools/compile_shaders.py}.
 */
public final class VoxySpirv {
    private VoxySpirv() {}

    /**
     * @param source Voxy shader id, for example {@code voxy:lod/gl46/cmdgen.comp}
     * @param variant variant name from {@code tools/shader_variants.json}
     */
    public static ByteBuffer load(String source, String variant) {
        String normalized = source.startsWith("voxy:") ? source.substring(5) : source;
        int dot = normalized.lastIndexOf('.');
        if (dot < 0) {
            throw new IllegalArgumentException("Shader source has no stage extension: " + source);
        }
        String stage = normalized.substring(dot + 1);
        String stem = normalized.substring(0, dot);
        String path = "/assets/voxy/shaders/spirv/" + stem + "-" + variant + "." + stage + ".spv";
        return loadResource(path);
    }

    public static ByteBuffer loadResource(String path) {
        try (InputStream in = VoxySpirv.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("SPIR-V resource not found: " + path);
            }
            byte[] bytes = in.readAllBytes();
            if (bytes.length < 4 || bytes[0] != 0x03 || bytes[1] != 0x02 || bytes[2] != 0x23 || bytes[3] != 0x07) {
                throw new IllegalStateException("Invalid SPIR-V header: " + path);
            }
            ByteBuffer buffer = MemoryUtil.memAlloc(bytes.length);
            buffer.put(bytes).flip();
            return buffer;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read SPIR-V resource: " + path, e);
        }
    }

    public static ByteBuffer tryLoad(String source, String variant) {
        try {
            return load(source, variant);
        } catch (RuntimeException e) {
            Logger.warn("Failed to load SPIR-V for " + source + " [" + variant + "]: " + e.getMessage());
            return null;
        }
    }
}
