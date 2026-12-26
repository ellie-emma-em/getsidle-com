package com.sidle.protocol.test;

import com.sidle.protocol.core.Time;

final class FakeTime implements Time {
    private long nowMillis;

    FakeTime(long nowMillis) {
        this.nowMillis = nowMillis;
    }

    @Override
    public long nowMillis() {
        return nowMillis;
    }

    void setNowMillis(long nowMillis) {
        this.nowMillis = nowMillis;
    }

    void advance(long deltaMillis) {
        nowMillis += deltaMillis;
    }
}
