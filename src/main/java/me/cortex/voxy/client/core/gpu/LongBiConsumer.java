package me.cortex.voxy.client.core.gpu;

/** A consumer accepting two {@code long} values (address and size). */
@FunctionalInterface
public interface LongBiConsumer {
    void accept(long first, long second);
}
