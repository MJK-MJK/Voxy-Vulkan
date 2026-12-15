package me.cortex.voxy.client.core;

import com.mojang.renderpearl.api.device.GpuDevice;

import java.util.Locale;

/**
 * Tracks the RenderPearl backend selected by Minecraft.
 *
 * <p>The OpenGL path is unchanged; Vulkan uses native RenderPearl resources
 * and Voxy's own raw LoD graphics pass. Detecting the backend centrally keeps
 * the two paths isolated.</p>
 */
public final class VoxyBackend {
    public enum Kind {
        OPENGL,
        VULKAN,
        UNKNOWN
    }

    private static volatile Kind current = Kind.UNKNOWN;
    private static volatile String name = "unknown";

    private VoxyBackend() {}

    public static synchronized void initialize(GpuDevice device) {
        String detected = null;
        try {
            if (device != null && device.getDeviceInfo() != null) {
                detected = device.getDeviceInfo().backendName();
            }
        } catch (Throwable ignored) {
            // Fall back to the class name below; device info is diagnostic only.
        }
        if (detected == null || detected.isBlank()) {
            detected = device == null ? "unknown" : device.getClass().getSimpleName();
        }

        name = detected;
        String lower = detected.toLowerCase(Locale.ROOT);
        if (lower.contains("vulkan")) {
            current = Kind.VULKAN;
        } else if (lower.contains("opengl") || lower.equals("gl") || lower.contains("glbackend")) {
            current = Kind.OPENGL;
        } else {
            current = Kind.UNKNOWN;
        }
    }

    public static Kind current() {
        return current;
    }

    public static String name() {
        return name;
    }

    public static boolean isOpenGL() {
        return current == Kind.OPENGL;
    }

    public static boolean isVulkan() {
        return current == Kind.VULKAN;
    }

    /**
     * Whether the current backend can run Voxy's renderer.
     *
     * <p>Both OpenGL and Vulkan now have a complete LoD path. Unknown backends
     * remain disabled until their resources and command encoding are known.</p>
     */
    public static boolean supportsVoxyRendering() {
        return current == Kind.OPENGL || current == Kind.VULKAN;
    }
}
