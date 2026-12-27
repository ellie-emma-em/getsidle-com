package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.Time;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Mesh reachability is distinct from direct contact and hybrid-send readiness. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ReachabilityConformanceTest {

    @Test
    public void relayedOriginIsReachableButNotKeyedAndReplayDoesNotRefreshIt() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String namespace = "reachability-conformance";
        clear(context, namespace);
        IdentityVault local = phone();
        IdentityVault origin = phone();
        IdentityRelay relay = new IdentityRelay(phone());
        MutableClock clock = new MutableClock();
        LocalStore store = new LocalStore(context, local, namespace);
        File photoRoot = new File(context.getCacheDir(), "reachability-conformance-photos");
        MeshController controller = new MeshController(context, local, store,
                callback -> new LoopbackRadio(), clock, new PhotoFiles(photoRoot));
        try {
            assertTrue(controller.start());
            String frame = relay.frame(origin.identityHash(), clock.nowMillis(), 1L);
            controller.onRemoteFrame(frame, -70);

            PeerProfile profile = controller.profile(origin.identityHash());
            assertNotNull(profile);
            assertFalse(profile.hasPublicKey());
            assertFalse(HybridCapability.verifies(profile));
            assertEquals(1, controller.othersInRange());
            assertEquals(1, controller.nearbyPeers().size());
            assertFalse(controller.nearbyPeers().get(0).direct);
            assertFalse(controller.nearbyPeers().get(0).hasPublicKey);
            NearbyView.Entry entry = find(controller.nearbyView(), origin.identityHash());
            assertTrue(entry.isReachable());
            assertFalse(entry.isDirect());
            assertThrows(IllegalStateException.class,
                    () -> controller.sendMessage(origin.identityHash(), "must wait for keys"));

            // Replaying exactly the same origin observation just before and after the boundary does
            // not turn an old relay into fresh presence. It remains mesh evidence, never a key.
            clock.now += RangeWatch.OUT_OF_RANGE_AFTER_MS - 1L;
            controller.onRemoteFrame(frame, -65);
            assertEquals(1, controller.othersInRange());
            clock.now += 2L;
            controller.onRemoteFrame(frame, -60);
            assertEquals(0, controller.othersInRange());
            assertFalse(controller.profile(origin.identityHash()).hasPublicKey());
        } finally {
            controller.stop();
            clear(context, namespace);
        }
    }

    private static NearbyView.Entry find(List<NearbyView.Entry> entries, String identity) {
        for (NearbyView.Entry entry : entries) {
            if (identity.equals(entry.identityHash())) {
                return entry;
            }
        }
        throw new AssertionError("Missing nearby entry " + identity);
    }

    private static final class IdentityRelay {
        private final IdentityVault vault;

        IdentityRelay(IdentityVault vault) {
            this.vault = vault;
        }

        String frame(String origin, long observedAt, long nonce) {
            return "R|" + origin + "|" + observedAt + "|2|"
                    + vault.identityHash() + "|" + nonce;
        }
    }

    private static final class MutableClock implements Time {
        long now = 1_700_000_000_000L;

        @Override
        public long nowMillis() {
            return now;
        }
    }

    private static final class LoopbackRadio implements MeshRadio {
        private final List<Cell> relays = new ArrayList<Cell>();
        private boolean running;

        @Override
        public boolean start(byte[] identityHash) {
            running = true;
            return true;
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public void requestSync() {
        }

        @Override
        public int relayQueueSize() {
            return relays.size();
        }

        @Override
        public List<Cell> takeRelays(int maximum) {
            int count = Math.min(Math.max(0, maximum), relays.size());
            List<Cell> taken = new ArrayList<Cell>(relays.subList(0, count));
            relays.subList(0, count).clear();
            return taken;
        }

        @Override
        public void requeueRelays(List<Cell> cells) {
            if (cells != null) {
                relays.addAll(cells);
            }
        }

        @Override
        public void onReceive(Object frame) {
        }

        @Override
        public void onSend(Object frame) {
            if (frame instanceof Cell) {
                relays.add((Cell) frame);
            }
        }

        @Override
        public boolean isAvailable() {
            return running;
        }
    }

    private static IdentityVault phone() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return new IdentityVault(generator.generateKeyPair());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void clear(Context context, String namespace) {
        for (String name : new String[]{"sidle.state." + namespace, "sidle.vault." + namespace}) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }
}
