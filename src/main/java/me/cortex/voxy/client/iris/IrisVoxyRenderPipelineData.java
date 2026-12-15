package me.cortex.voxy.client.iris;

import com.google.common.collect.ImmutableSet;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlBuffer;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import kroppeb.stareval.function.FunctionReturn;
import kroppeb.stareval.function.Type;
import me.cortex.voxy.client.core.IrisVoxyRenderPipeline;
import me.cortex.voxy.client.core.rendering.util.LightMapHelper;
import me.cortex.voxy.client.mixin.iris.IrisRenderingPipelineAccessor;
import me.cortex.voxy.common.Logger;
import net.irisshaders.iris.backend.IrisImage;
import net.irisshaders.iris.gl.buffer.ShaderStorageBuffer;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import net.irisshaders.iris.gl.image.ImageHolder;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.sampler.SamplerHolder.TextureBinding;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.uniform.UniformType;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.transform.ShaderResourceLayout;
import net.irisshaders.iris.pipeline.transform.Std140Type;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.uniforms.buffer.FrameUniforms;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import net.irisshaders.iris.uniforms.custom.cached.BooleanCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.CachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Float2VectorCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Float3VectorCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Float4MatrixCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Float4VectorCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.FloatCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Int2VectorCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.Int3VectorCachedUniform;
import net.irisshaders.iris.uniforms.custom.cached.IntCachedUniform;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.util.*;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.lwjgl.opengl.ARBDirectStateAccess.glBindTextureUnit;
import static org.lwjgl.opengl.ARBUniformBufferObject.glBindBufferBase;
import static org.lwjgl.opengl.GL33C.glBindSampler;
import static org.lwjgl.opengl.GL42C.GL_READ_WRITE;
import static org.lwjgl.opengl.GL42C.glBindImageTexture;
import static org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER;

public class IrisVoxyRenderPipelineData {
    public IrisVoxyRenderPipeline thePipeline;
    public final int[] opaqueDrawTargets;
    public final int[] translucentDrawTargets;
    private final String opaquePatch;
    private final String translucentPatch;
    private final StructLayout uniforms;
    private final Runnable blendingSetup;
    private final ImageSet imageSet;
    private final SSBOSet ssboSet;
    public final boolean renderToVanillaDepth;
    public final float[] resolutionScale;
    public final String TAA;
    public final boolean useViewportDims;
    public final boolean deferTranslucency;
    public final boolean skipShaderDepthHackFix;
    public final boolean useDynamicFarPlane;

    private IrisVoxyRenderPipelineData(IrisShaderPatch patch, int[] opaqueDrawTargets, int[] translucentDrawTargets, StructLayout uniformSet, Runnable blendingSetup, ImageSet imageSet, SSBOSet ssboSet) {
        this.opaqueDrawTargets = opaqueDrawTargets;
        this.translucentDrawTargets = translucentDrawTargets;
        this.opaquePatch = patch.getPatchOpaqueSource();
        this.translucentPatch = patch.getPatchTranslucentSource();
        this.uniforms = uniformSet;
        this.blendingSetup = blendingSetup;
        this.imageSet = imageSet;
        this.ssboSet = ssboSet;
        this.renderToVanillaDepth = patch.emitToVanillaDepth();
        this.TAA = patch.getTAAShift();
        this.resolutionScale = patch.getRenderScale();
        this.useViewportDims = patch.useViewportDims();
        this.deferTranslucency = patch.deferedTranslucentRendering();
        this.skipShaderDepthHackFix = patch.skipShaderDepthHackFix();
        this.useDynamicFarPlane = patch.useDynamicFarPlane();
    }

    public SSBOSet getSsboSet() {
        return this.ssboSet;
    }

    public ImageSet getImageSet() {
        return this.imageSet;
    }

    public StructLayout getUniforms() {
        return this.uniforms;
    }
    public Runnable getBlender() {
        return this.blendingSetup;
    }
    public String opaqueFragPatch() {
        return this.opaquePatch;
    }
    public String translucentFragPatch() {
        return this.translucentPatch;
    }


    public static IrisVoxyRenderPipelineData buildPipeline(IrisRenderingPipeline ipipe, IrisShaderPatch patch, CustomUniforms cu, ShaderStorageBufferHolder ssboHolder) {
        var uniforms = createUniformSet(ipipe, cu, patch);


        var imageSet = createImageSet(ipipe, patch);

        var ssboSet = createSSBOLayouts(patch.getSSBOs(), ssboHolder);

        var opaqueDrawTargets = getDrawBuffers(patch.getOpqaueTargets(), ipipe.getFlippedAfterPrepare(), ((IrisRenderingPipelineAccessor)ipipe).getRenderTargets());
        var translucentDrawTargets = getDrawBuffers(patch.getTranslucentTargets(), ipipe.getFlippedAfterPrepare(), ((IrisRenderingPipelineAccessor)ipipe).getRenderTargets());



        //TODO: need to transform the string patch with the uniform decleration aswell as sampler declerations
        return new IrisVoxyRenderPipelineData(patch, opaqueDrawTargets, translucentDrawTargets, uniforms, patch.createBlendSetup(), imageSet, ssboSet);
    }

    private static int[] getDrawBuffers(int[] targets, ImmutableSet<Integer> stageWritesToAlt, RenderTargets rt) {
        int[] targetTextures = new int[targets.length];
        for(int i = 0; i < targets.length; i++) {
            RenderTarget target = rt.getOrCreate(targets[i]);
            boolean alt = stageWritesToAlt.contains(targets[i]);
            // Iris 1.12.3 render targets are RenderPearl views. The GL backend
            // still exposes a raw texture name through GlTextureView.glId().
            targetTextures[i] = GlTextureViewBridge.glId(target.getTextureView(alt, false));
        }
        return targetTextures;
    }


    private static String convertToGlslType(UniformType type) {
        return switch (type) {
            case INT -> "int";
            case FLOAT -> "float";
            case MAT3 -> "mat3";
            case MAT4 -> "mat4";
            case VEC2 -> "vec2";
            case VEC2I -> "ivec2";
            case VEC3 -> "vec3";
            case VEC3I -> "ivec3";
            case VEC4 -> "vec4";
            case VEC4I -> "ivec4";
        };
    }

    private static UniformType uniformTypeOf(Std140Type type) {
        return switch (type.glsl()) {
            case "int", "bool" -> UniformType.INT;
            case "float" -> UniformType.FLOAT;
            case "mat3" -> UniformType.MAT3;
            case "mat4" -> UniformType.MAT4;
            case "vec2" -> UniformType.VEC2;
            case "ivec2" -> UniformType.VEC2I;
            case "vec3" -> UniformType.VEC3;
            case "ivec3" -> UniformType.VEC3I;
            case "vec4" -> UniformType.VEC4;
            case "ivec4" -> UniformType.VEC4I;
            default -> throw new IllegalArgumentException("Unsupported uniform type: " + type.glsl());
        };
    }

    public boolean shouldDeferTranslucency() {
        return false;
    }

    public record StructLayout(int size, String layout, LongConsumer updater) {}
    /**
     * Iris 1.12.3 stores every non-dynamic uniform in a shared std140 frame
     * uniform buffer exposed through {@link FrameUniforms}. Instead of
     * intercepting uniform registration (the old 1.11.x approach) Voxy mirrors
     * that layout exactly and copies the buffer into its own UBO each frame.
     */
    private static StructLayout createUniformSet(IrisRenderingPipeline ipipe, CustomUniforms cu, IrisShaderPatch patch) {
        var frame = ipipe.getFrameUniforms();
        if (frame == null) return null;

        var layout = frame.getLayout();
        var uniforms = layout.uniforms();
        if (uniforms.isEmpty()) return null;

        // Shader packs declare their own aliases in the Voxy patch source. BSL, for
        // example, emits `mat4 gbufferModelView = vxModelView;` and
        // `float fogDensity = ...;` in voxy_opaque.glsl. Those names are NOT in
        // voxy.json's "uniforms" list on purpose. Iris' frame UBO still contains
        // them, so a full mirror of that UBO redeclares them in Voxy's own struct
        // and GLSL fails with C1038. Keep the byte layout identical (so the whole
        // buffer can still be memcpy'd) but only expose the names the pack asked
        // for; everything else gets a private, mangled name.
        Set<String> requested = new HashSet<>(Arrays.asList(patch.getUniformList()));

        StringBuilder struct = new StringBuilder("{\n");
        var ordered = uniforms.entrySet().stream()
                .sorted(Comparator.comparingInt(e -> e.getValue().offset()))
                .toList();
        int hidden = 0;
        for (var entry : ordered) {
            String name = requested.contains(entry.getKey()) ? entry.getKey() : "voxyHiddenUniform" + hidden++;
            struct.append("\t").append(entry.getValue().type().declaration(name)).append("\n");
        }
        struct.append("}");

        int size = layout.uniformBufferSize();
        LongConsumer updater = ptr -> {
            var data = frame.data();
            MemoryUtil.memCopy(MemoryUtil.memAddress(data), ptr, size);
        };
        return new StructLayout(size, struct.toString(), updater);
    }

    private record TextureWSampler(String name, IntSupplier texture, IntSupplier sampler) { }
    private record TextureWImage(String name, IntSupplier texture, InternalTextureFormat format, String imageType) { }
    public record ImageSet(String layout, IntConsumer bindingFunction) {

    }

    private static String imageType(InternalTextureFormat format, String declared) {
        if (declared != null && !declared.isBlank()) return declared;
        return switch (format.getShaderDataType().name()) {
            case "INT" -> "iimage2D";
            case "UINT" -> "uimage2D";
            default -> "image2D";
        };
    }

    private static String imageFormat(InternalTextureFormat format) {
        // Most enum names already match GLSL sized formats once lower-cased.
        // RGBA is the unsized legacy format; images require a sized format.
        return format == InternalTextureFormat.RGBA ? "rgba8" : format.name().toLowerCase(Locale.ROOT);
    }

    private static ImageSet createImageSet(IrisRenderingPipeline ipipe, IrisShaderPatch patch) {
        var samplerDataSet = patch.getSamplerSet();
        var imageDataSet = patch.getImageSet();
        Set<String> samplerNameSet = new LinkedHashSet<>(samplerDataSet.keySet());
        Set<String> imageNameSet = new LinkedHashSet<>(imageDataSet.keySet());
        if (samplerNameSet.isEmpty() && imageNameSet.isEmpty()) return null;

        Set<TextureWSampler> samplerSet = new LinkedHashSet<>();
        Set<TextureWImage> imageSet = new LinkedHashSet<>();

        // Built up the external samplers list
        Map<String, IntSupplier> externalTextures = new HashMap<>();
        externalTextures.put("lightmap", LightMapHelper::getLightmapTextureId);

        SamplerHolder samplerBuilder = new SamplerHolder() {
            @Override
            public boolean hasSampler(String s) {
                return samplerNameSet.contains(s);
            }

            private String name(String... names) {
                for (var name : names) {
                    if (samplerNameSet.contains(name)) return name;
                }
                return null;
            }

            @Override
            public boolean addTextureSampler(TextureBinding binding, boolean draw, String... names) {
                var name = this.name(names);
                if (name == null) return false;
                samplerSet.add(new TextureWSampler(name,
                    () -> GlTextureViewBridge.glId(binding.texture() == null ? null : binding.texture().get()),
                    () -> {
                        var sampler = binding.sampler() == null ? null : binding.sampler().get();
                        return sampler == null ? -1 : sampler.getId();
                    }));
                return true;
            }

            @Override
            public void addExternalSampler(int texture, String... names) {
                var name = this.name(names);
                if (name == null) return;
                var ex = externalTextures.get(name);
                if (ex != null) {
                    samplerSet.add(new TextureWSampler(name, ex, () -> 0));//unbind any sampler and use the externalTextureSupplier
                } else {
                    samplerSet.add(new TextureWSampler(name, () -> texture, () -> -1));
                }
            }
        };

        // Iris 1.12.3 splits texture images and generic images. Collect both so
        // shader packs can declare `uniform image2D` in their Voxy patch.
        ImageHolder imageBuilder = new ImageHolder() {
            @Override
            public boolean hasImage(String name) {
                return imageNameSet.contains(name);
            }

            @Override
            public void addTextureImage(Supplier<GpuTextureView> view, InternalTextureFormat format, String name) {
                if (!hasImage(name)) return;
                imageSet.add(new TextureWImage(name,
                    () -> GlTextureViewBridge.glId(view == null ? null : view.get()),
                    format, imageType(format, imageDataSet.get(name))));
            }

            @Override
            public void addImage(Supplier<IrisImage> image, InternalTextureFormat format, String name) {
                if (!hasImage(name)) return;
                imageSet.add(new TextureWImage(name,
                    () -> {
                        var img = image == null ? null : image.get();
                        return img == null ? 0 : (int) img.getView();
                    },
                    format, imageType(format, imageDataSet.get(name))));
            }
        };

        ipipe.addGbufferOrShadowSamplers(samplerBuilder, imageBuilder, ipipe::getFlippedAfterPrepare,
            false, true, true, false, WorldRenderTargets.Phase.OPAQUE);

        if (samplerSet.size() != samplerNameSet.size()) {
            Logger.error("Did not find all requested samplers. Found [" + samplerSet.stream().map(a -> a.name).collect(Collectors.joining(", ")) + "] expected " + samplerNameSet);
        }
        if (imageSet.size() != imageNameSet.size()) {
            Logger.error("Did not find all requested images. Found [" + imageSet.stream().map(a -> a.name).collect(Collectors.joining(", ")) + "] expected " + imageNameSet);
        }

        StringBuilder builder = new StringBuilder();
        TextureWSampler[] samplers = new TextureWSampler[samplerSet.size()];
        int i = 0;
        for (var entry : samplerSet) {
            samplers[i] = entry;
            builder.append("layout(binding=(BASE_SAMPLER_BINDING_INDEX+").append(i).append(")) uniform ")
                .append(samplerDataSet.getOrDefault(entry.name, "sampler2D"))
                .append(" ").append(entry.name).append(";\n");
            i++;
        }

        TextureWImage[] images = new TextureWImage[imageSet.size()];
        if (images.length > 0) {
            builder.append("#define BASE_IMAGE_BINDING_INDEX (BASE_SAMPLER_BINDING_INDEX + ").append(samplers.length).append(")\n");
        }
        i = 0;
        for (var entry : imageSet) {
            images[i] = entry;
            builder.append("layout(binding=(BASE_IMAGE_BINDING_INDEX+").append(i).append("), ")
                .append(imageFormat(entry.format)).append(") uniform ")
                .append(entry.imageType).append(" ").append(entry.name).append(";\n");
            i++;
        }

        IntConsumer bindingFunction = base -> {
            int unit = base;
            for (var sampler : samplers) {
                glBindTextureUnit(unit, sampler.texture.getAsInt());
                int samplerId = sampler.sampler.getAsInt();
                glBindSampler(unit, samplerId > 0 ? samplerId : 0);
                unit++;
            }
            for (int j = 0; j < images.length; j++) {
                var image = images[j];
                int texture = image.texture.getAsInt();
                if (texture != 0) {
                    glBindImageTexture(unit + j, texture, 0, false, 0, GL_READ_WRITE, image.format.getGlFormat());
                }
            }
        };
        return new ImageSet(builder.toString(), bindingFunction);
    }

    public record SSBOSet(String layout, IntConsumer bindingFunction){}
    private record SSBOBinding(int irisIndex, int bindingOffset) {}
    private static SSBOSet createSSBOLayouts(Int2ObjectMap<String> ssbos, ShaderStorageBufferHolder ssboStore) {
        if (ssboStore == null) return null;//If there is no store, there cannot be any ssbos
        if (ssbos.isEmpty()) return null;
        String header = "";
        if (ssbos.containsKey(-1)) header = ssbos.remove(-1);
        StringBuilder builder = new StringBuilder(header);
        builder.append("\n");
        SSBOBinding[] bindings = new SSBOBinding[ssbos.size()];
        int i = 0;
        for (var entry : ssbos.int2ObjectEntrySet()) {
            var val = entry.getValue();
            bindings[i] = new SSBOBinding(entry.getIntKey(), i);
            builder.append("layout(binding = (BUFFER_BINDING_INDEX_BASE+").append(i).append(")) restrict buffer IrisBufferBinding").append(i);
            builder.append(" ").append(val).append(";\n");
            i++;
        }
        IntConsumer bindingFunction = base->{
            for (var binding : bindings) {
                var buffer = ssboStore.getBuffer(binding.irisIndex);
                var gpuBuffer = buffer == null ? null : buffer.buffer();
                if (!(gpuBuffer instanceof GlBuffer glBuffer)) {
                    throw new IllegalStateException("Iris SSBO " + binding.irisIndex + " is not an OpenGL buffer");
                }
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, base + binding.bindingOffset, glBuffer.handle());
            }
        };
        return new SSBOSet(builder.toString(), bindingFunction);
    }
}
