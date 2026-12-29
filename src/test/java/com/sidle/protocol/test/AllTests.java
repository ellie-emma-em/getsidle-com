package com.sidle.protocol.test;

public final class AllTests {
    private AllTests() {
    }

    public static void main(String[] args) {
        DataModelTests.register();
        FreshnessDistanceInterestTests.register();
        MotionGossipTests.register();
        TransportTests.register();
        IntegrationPortabilityTests.register();
        ConnectPolicyTests.register();
        GroupModelTests.register();
        RoomFlowTests.register();
        RoomLineTests.register();
        FloodPolicyTests.register();
        EnvelopeTests.register();
        MessageRecordTests.register();
        PeerProfileTests.register();
        ProfileTests.register();
        HistoryMergeTests.register();
        PhotoTests.register();
        PhotoIndexTests.register();
        NearbyViewTests.register();
        UiTextTests.register();
        JpegExifTests.register();
        SimulationMeshTests.register();
        Harness.finish();
    }
}
