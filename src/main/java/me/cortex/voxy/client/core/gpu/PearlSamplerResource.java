package me.cortex.voxy.client.core.gpu;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;

import java.util.OptionalDouble;

final class PearlSamplerResource implements VoxySampler {
    private final GpuSampler sampler;

    PearlSamplerResource(boolean linear, boolean repeat, int maxAnisotropy) {
        AddressMode address = repeat ? AddressMode.REPEAT : AddressMode.CLAMP_TO_EDGE;
        FilterMode filter = linear ? FilterMode.LINEAR : FilterMode.NEAREST;
        this.sampler = VoxyGpu.device().createSampler(address, address, filter, filter,
            maxAnisotropy, OptionalDouble.empty());
    }

    @Override
    public GpuSampler pearl() {
        return this.sampler;
    }

    @Override
    public void close() {
        if (!this.sampler.isClosed()) this.sampler.close();
    }
}
