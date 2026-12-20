package me.cortex.voxy.client.iris;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.FrameBufferCache;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.backend.opengl.GlTextureView;
import me.cortex.voxy.client.core.VoxyBackend;

import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL14C.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL45C.glCreateTextures;
import static org.lwjgl.opengl.GL45C.glTextureStorage2D;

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
    private static GpuTextureView PLACEHOLDER;

    /**
     * A stable, permanently-valid 1x1 depth view used when Voxy's own depth
     * target is not allocated yet (e.g. while the render pipeline is being
     * rebuilt). Iris requires every registered sampler to resolve to a valid,
     * non-closed view; returning null makes it log "missing or closed sampler
     * texture" and bind an empty texture.
     */
    public static synchronized GpuTextureView placeholder() {
        // This bridge wraps raw GL texture names. On the Vulkan backend there
        // is no GL context, so glCreateTextures would abort the JVM in LWJGL.
        // Vulkan LoD never samples these views, so return no placeholder.
        if (VoxyBackend.isVulkan()) return null;
        if (PLACEHOLDER != null) return PLACEHOLDER;
        int glId = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(glId, 1, GL_DEPTH_COMPONENT24, 1, 1);
        PLACEHOLDER = depthView(glId, 1, 1, GpuFormat.D32_FLOAT);
        return PLACEHOLDER;
    }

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
        if (cached != null && !cached.isClosed() && !cached.texture().isClosed()) return cached;
        try {
            // GlTexture's constructor is (usage, label, format, w, h, depth, mips, id, fboCache):
            // the FIRST int becomes usage() and the EIGHTH becomes the stored GL id (see
            // BaseGpuTexture and GlTexture.glId()). Passing them the other way round makes
            // resolve() see usage without TEXTURE_BINDING and makes glId() return the usage
            // value, so Iris binds the wrong texture and reports target mismatches.
            int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
            var texture = TEXTURE_CTOR.newInstance(usage, "Voxy depth " + glId, format,
                Math.max(width, 1), Math.max(height, 1), 1, 1, glId, null);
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
