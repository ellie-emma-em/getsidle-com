package com.sidle.protocol.test;

public final class AllTests {
    private AllTests() {
    }

    public static void main(String[] args) {
        DataModelTests.register();
        FreshnessDistanceInterestTests.register();
        MotionGossipTests.register();
        TransportEncryptionBatteryTests.register();
        IntegrationPortabilityTests.register();
        ConnectPolicyTests.register();
        GroupModelTests.register();
        RoomFlowTests.register();
        RoomMembershipTests.register();
        RoomKeyGenerationTests.register();
        RoomDirectoryTests.register();
        RoomRosterTests.register();
        KeyCatchUpTests.register();
        RoomSealTests.register();
        EnvelopeTests.register();
        MessageRecordTests.register();
        RoomRecordTests.register();
        PeerProfileTests.register();
        ProfileTests.register();
        SealedHoldTests.register();
        HistoryMergeTests.register();
        PhotoTests.register();
        PhotoIndexTests.register();
        NearbyViewTests.register();
        UiTextTests.register();
        AffinityGroupTests.register();
        JpegExifTests.register();
        SimulationMeshTests.register();
        Harness.finish();
    }
}
