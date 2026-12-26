package com.sidle.app;

import com.sidle.protocol.core.Time;

/** Wall-clock source for freshness. */
public final class SystemTime implements Time {
    @Override
    public long nowMillis() {
        return System.currentTimeMillis();
    }
}
