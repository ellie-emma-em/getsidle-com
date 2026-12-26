package com.sidle.protocol.test;

import com.sidle.protocol.extension.Battery;

final class FakeBattery implements Battery {
    private final Double levelFraction;
    private final Integer timeToEmptyMinutes;

    FakeBattery(Double levelFraction, Integer timeToEmptyMinutes) {
        this.levelFraction = levelFraction;
        this.timeToEmptyMinutes = timeToEmptyMinutes;
    }

    @Override
    public Double levelFraction() {
        return levelFraction;
    }

    @Override
    public Integer timeToEmptyMinutes() {
        return timeToEmptyMinutes;
    }
}
