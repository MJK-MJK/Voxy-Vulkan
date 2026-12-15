package me.cortex.voxy.client.iris;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.FrameBufferCache;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.backend.opengl.GlTextureView;

import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;

/**
 * Bridges raw OpenGL texture names owned by Voxy into the GpuTextureView
 * abstraction introduced by Iris 1.12.3 / RenderPearl.
 *
 * Voxy renders with direct GL calls, so the wrapped views must never be
 * closed (closing a GlTexture deletes the underlying GL texture).
 */
public final class GlTextureViewBridge {
    private static final Constructor<GlTexture> TEXTURE_CTOR;
    private static final Constructor<GlTextureView> VIEW_CTOR;

    static {
        try {
            Constructor<GlTexture> tc = GlTexture.class.getDeclaredConstructor(int.class, String.class,
                GpuFormat.class, int.class, int.class, int.class, int.class, int.class, FrameBufferCache.class);
            tc.setAccessible(true);
            TEXTURE_CTOR = tc;

            Constructor<GlTextureView> vc = GlTextureView.class.getDeclaredConstructor(GlTexture.class,
                int.class, int.class, FrameBufferCache.class);
            vc.setAccessible(true);
            VIEW_CTOR = vc;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final Map<Integer, GpuTextureView> CACHE = new HashMap<>();

    /**
     * Wraps a raw GL texture name in a depth-float view. The returned view is
     * shared and must not be closed.
     */
    public static synchronized GpuTextureView depthView(int glId, int width, int height) {
        return depthView(glId, width, height, GpuFormat.D32_FLOAT);
    }

    /**
     * Wraps a raw GL texture name in a view matching the supplied depth format.
     * Only the GL texture name is used when Voxy binds the sampler; the format
     * and dimensions exist to satisfy RenderPearl's object model.
     */
    public static synchronized GpuTextureView depthView(int glId, int width, int height, GpuFormat format) {
        if (glId == 0) return null;
        var cached = CACHE.get(glId);
        if (cached != null) return cached;
        try {
            int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
            var texture = TEXTURE_CTOR.newInstance(glId, "Voxy depth " + glId, format,
                Math.max(width, 1), Math.max(height, 1), 1, 1, usage, null);
            var view = VIEW_CTOR.newInstance(texture, 0, 1, null);
            CACHE.put(glId, view);
            return view;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("failed to wrap GL texture " + glId, e);
        }
    }

    /** Returns the raw GL texture name of a RenderPearl view, or 0 when unavailable. */
    public static int glId(GpuTextureView view) {
        if (view instanceof GlTextureView glView) {
            return glView.glId();
        }
        if (view != null && view.texture() instanceof GlTexture glTexture) {
            return glTexture.glId();
        }
        return 0;
    }
}
