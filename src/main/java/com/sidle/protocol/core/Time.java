package com.sidle.protocol.core;

/** Injectable clock seam for deterministic protocol rules. */
public interface Time {
    long nowMillis();
}
